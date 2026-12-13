package com.persona.android.network

import com.persona.android.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Full Persona Gateway client:
 * - Cookie-based auth (/api/auth/login with rememberMe=true, /api/auth/check, /api/auth/logout)
 * - Short-lived single-use WS ticket (/api/ws-token) -> wss://<host>/ws?token=<ticket>
 * - Streaming chat, webchat thread list/rename/delete, ultra toggle, ask_user, voice STT/TTS
 * - Multi-client real-time sync across web and companion devices
 */
class PersonaClient(private val prefs: SecurePrefs) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val cookieStore = ConcurrentHashMap<String, MutableMap<String, Cookie>>()

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val hostMap = cookieStore.getOrPut(url.host) { ConcurrentHashMap() }
            val now = System.currentTimeMillis()
            for (c in cookies) {
                if (c.expiresAt <= now || c.value.isEmpty()) {
                    hostMap.remove(c.name)
                } else {
                    hostMap[c.name] = c
                }
            }
            persistCookies(url.host)
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            restoreCookiesIfEmpty(url.host)
            val now = System.currentTimeMillis()
            val hostMap = cookieStore[url.host] ?: return emptyList()
            val expired = hostMap.entries.filter { it.value.expiresAt <= now }.map { it.key }
            if (expired.isNotEmpty()) {
                expired.forEach { hostMap.remove(it) }
                persistCookies(url.host)
            }
            return hostMap.values.toList()
        }
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    private val _events = MutableSharedFlow<WsEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<WsEvent> = _events.asSharedFlow()

    @Volatile
    private var webSocket: WebSocket? = null
    @Volatile
    private var isOpen = false
    private val isConnecting = AtomicBoolean(false)
    private val socketGeneration = AtomicLong(0L)
    private val reconnectAttempt = AtomicInteger(0)
    private var reconnectJob: Job? = null
    @Volatile
    private var manuallyClosed = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun baseUrl(): String = prefs.serverUrl.trim().trimEnd('/')

    private fun persistCookies(host: String) {
        val map = cookieStore[host] ?: return
        val now = System.currentTimeMillis()
        val serialized = map.values
            .filter { it.expiresAt > now && it.value.isNotEmpty() }
            .joinToString("; ") { "${it.name}=${it.value}|${it.expiresAt}" }
        prefs.sessionCookieHeader = serialized.ifBlank { null }
    }

    private fun restoreCookiesIfEmpty(host: String) {
        if (cookieStore[host]?.isNotEmpty() == true) return
        val raw = prefs.sessionCookieHeader ?: return
        val map = cookieStore.getOrPut(host) { ConcurrentHashMap() }
        val now = System.currentTimeMillis()
        val defaultExpiry = now + TimeUnit.DAYS.toMillis(30)
        var droppedExpired = false
        raw.split(";").map { it.trim() }.filter { it.contains("=") }.forEach { pair ->
            val idx = pair.indexOf('=')
            val name = pair.substring(0, idx).trim()
            val rhs = pair.substring(idx + 1).trim()
            val pipeIdx = rhs.lastIndexOf('|')
            val (value, expiresAt) = if (pipeIdx > 0) {
                val parsedExp = rhs.substring(pipeIdx + 1).toLongOrNull()
                if (parsedExp != null) rhs.substring(0, pipeIdx) to parsedExp
                else rhs to defaultExpiry
            } else {
                rhs to defaultExpiry
            }
            if (expiresAt <= now) {
                droppedExpired = true
                return@forEach
            }
            if (name.isNotEmpty() && value.isNotEmpty()) {
                val cookie = Cookie.Builder()
                    .name(name)
                    .value(value)
                    .domain(host)
                    .path("/")
                    .expiresAt(expiresAt)
                    .build()
                map[name] = cookie
            }
        }
        if (droppedExpired) {
            persistCookies(host)
        }
    }

    fun resolveAbsoluteUrl(pathOrUrl: String): String {
        if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) return pathOrUrl
        val cleanPath = if (pathOrUrl.startsWith("/")) pathOrUrl else "/$pathOrUrl"
        return "${baseUrl()}$cleanPath"
    }

    suspend fun checkAuth(): Result<AuthCheckResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl()}/api/auth/check")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.code == 401 || resp.code == 403) {
                    cookieStore.clear()
                    prefs.clearSession()
                    return@runCatching AuthCheckResponse(authenticated = false, needsAuth = true)
                }
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: $body")
                json.decodeFromString<AuthCheckResponse>(body)
            }
        }
    }

    suspend fun login(
        serverUrl: String,
        username: String,
        password: String,
        rememberMe: Boolean = true
    ): Result<LoginResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                prefs.serverUrl = serverUrl
                prefs.username = username
                cookieStore.clear()
                prefs.clearSession()

                val payload = json.encodeToString(
                    LoginRequest.serializer(),
                    LoginRequest(username = username, password = password, rememberMe = rememberMe)
                )
                val req = Request.Builder()
                    .url("${baseUrl()}/api/auth/login")
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val parsed = runCatching { json.decodeFromString<LoginResponse>(body) }.getOrNull()
                    if (!resp.isSuccessful || parsed?.ok != true) {
                        throw IOException(parsed?.error ?: "Login failed (HTTP ${resp.code})")
                    }
                    parsed
                }
            }
        }

    suspend fun logout() = withContext(Dispatchers.IO) {
        disconnectWebSocket()
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl()}/api/auth/logout")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().close()
        }
        cookieStore.clear()
        prefs.clearSession()
    }

    private class HttpAuthException(val code: Int, message: String) : IOException(message)

    private suspend fun fetchWsToken(): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl()}/api/ws-token")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw HttpAuthException(resp.code, "Session expired — please sign in again")
            }
            if (!resp.isSuccessful) throw IOException("ws-token failed (${resp.code})")
            json.decodeFromString<WsTokenResponse>(body).token
        }
    }

    val isConnected: Boolean
        get() = isOpen && webSocket != null

    fun connectWebSocket() {
        manuallyClosed = false
        reconnectAttempt.set(0)
        reconnectJob?.cancel()
        scope.launch { openSocketInternal() }
    }

    /**
     * Foreground / resume hook: reconnects immediately if disconnected or idle, without disrupting a live socket.
     */
    fun ensureConnected() {
        if (manuallyClosed) return
        if (isOpen && webSocket != null) return
        if (isConnecting.get()) return
        reconnectJob?.cancel()
        reconnectAttempt.set(0)
        scope.launch { openSocketInternal() }
    }

    fun disconnectWebSocket() {
        manuallyClosed = true
        socketGeneration.incrementAndGet()
        reconnectJob?.cancel()
        isConnecting.set(false)
        isOpen = false
        val old = webSocket
        webSocket = null
        old?.close(1000, "Client closed")
    }

    private suspend fun openSocketInternal() {
        if (manuallyClosed) return
        val gen = socketGeneration.incrementAndGet()
        isConnecting.set(true)
        isOpen = false

        val previous = webSocket
        webSocket = null
        previous?.cancel()

        val token = try {
            fetchWsToken()
        } catch (authErr: HttpAuthException) {
            if (socketGeneration.get() != gen) return
            isConnecting.set(false)
            cookieStore.clear()
            prefs.clearSession()
            _events.emit(WsEvent.AuthError(authErr.message ?: "Session expired", "auth-required"))
            return
        } catch (err: Throwable) {
            if (socketGeneration.get() != gen) return
            isConnecting.set(false)
            _events.emit(WsEvent.Disconnected(err.message ?: "Unable to reach server"))
            scheduleReconnect(gen)
            return
        }

        if (manuallyClosed || socketGeneration.get() != gen) {
            isConnecting.set(false)
            return
        }

        val httpBase = baseUrl()
        val wsBase = when {
            httpBase.startsWith("https://") -> "wss://" + httpBase.removePrefix("https://")
            httpBase.startsWith("http://") -> "ws://" + httpBase.removePrefix("http://")
            else -> "wss://$httpBase"
        }
        val wsUrl = if (token.isNotBlank()) "$wsBase/ws?token=$token" else "$wsBase/ws"

        val request = Request.Builder()
            .url(wsUrl)
            .header("Origin", httpBase)
            .build()

        val listener = object : WebSocketListener() {
            private fun isCurrent(ws: WebSocket): Boolean =
                socketGeneration.get() == gen && (webSocket === ws || webSocket == null)

            override fun onOpen(ws: WebSocket, response: Response) {
                if (socketGeneration.get() != gen || manuallyClosed) {
                    ws.cancel()
                    return
                }
                if (webSocket == null) {
                    webSocket = ws
                } else if (webSocket !== ws) {
                    ws.cancel()
                    return
                }
                isConnecting.set(false)
                isOpen = true
                reconnectAttempt.set(0)
                scope.launch {
                    _events.emit(WsEvent.Connected())
                    requestWebChatList()
                    requestCliSessions()
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                if (!isCurrent(ws)) return
                scope.launch { handleRawMessage(text) }
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (!isCurrent(ws)) return
                isConnecting.set(false)
                isOpen = false
                webSocket = null
                scope.launch {
                    _events.emit(WsEvent.Disconnected(reason.ifBlank { "Closed ($code)" }))
                    if (!manuallyClosed) scheduleReconnect(gen)
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (!isCurrent(ws)) return
                isConnecting.set(false)
                isOpen = false
                webSocket = null
                scope.launch {
                    val code = response?.code
                    if (code == 401 || code == 403) {
                        cookieStore.clear()
                        prefs.clearSession()
                        _events.emit(WsEvent.AuthError("Session expired — please sign in again", "auth-required"))
                    } else {
                        _events.emit(WsEvent.Disconnected(t.message ?: "Connection failed"))
                        if (!manuallyClosed) scheduleReconnect(gen)
                    }
                }
            }
        }

        val created = httpClient.newWebSocket(request, listener)
        if (socketGeneration.get() != gen || manuallyClosed) {
            created.cancel()
            isConnecting.set(false)
        } else {
            webSocket = created
        }
    }

    private fun scheduleReconnect(expectedGen: Long) {
        if (manuallyClosed || socketGeneration.get() != expectedGen) return
        reconnectJob?.cancel()
        val attempt = reconnectAttempt.getAndIncrement().coerceAtMost(6)
        val backoffMs = (1_500L * (1L shl attempt)).coerceAtMost(30_000L)
        reconnectJob = scope.launch {
            delay(backoffMs)
            if (!manuallyClosed && socketGeneration.get() == expectedGen) {
                openSocketInternal()
            }
        }
    }

    private fun sendJson(obj: JsonObject): Boolean {
        val ws = webSocket ?: return false
        return ws.send(obj.toString())
    }

    fun requestWebChatList(): Boolean =
        sendJson(buildJsonObject { put("type", "webchat:list") })

    fun requestChatHistory(sessionId: String): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        return sendJson(buildJsonObject {
            put("type", "chat:history-request")
            put("sessionId", valid)
        })
    }

    fun renameChat(sessionId: String, title: String): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        val type = if (WebChatIds.isCliSession(valid)) "cli:rename" else "webchat:rename"
        return sendJson(buildJsonObject {
            put("type", type)
            put("sessionId", valid)
            put("title", title.trim())
        })
    }

    fun renameWebChat(sessionId: String, title: String): Boolean = renameChat(sessionId, title)

    fun deleteWebChat(sessionId: String): Boolean {
        val valid = WebChatIds.normalizeOrNull(sessionId) ?: return false
        return sendJson(buildJsonObject {
            put("type", "webchat:delete")
            put("sessionId", valid)
        })
    }

    fun setUltraMode(sessionId: String, enabled: Boolean): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        return sendJson(buildJsonObject {
            put("type", if (WebChatIds.isCliSession(valid)) "session:ultra" else "webchat:ultra")
            put("sessionId", valid)
            put("enabled", enabled)
        })
    }

    fun toggleUltra(sessionId: String, enabled: Boolean): Boolean = setUltraMode(sessionId, enabled)

    fun setEffortLevel(sessionId: String, level: String): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        return sendJson(buildJsonObject {
            put("type", if (WebChatIds.isCliSession(valid)) "session:effort" else "webchat:effort")
            put("sessionId", valid)
            put("level", level)
        })
    }

    fun setAuthProfile(sessionId: String, profile: String): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        return sendJson(buildJsonObject {
            put("type", "auth_profile:set")
            put("sessionId", valid)
            put("profile", profile)
        })
    }

    fun bookmarkChat(sessionId: String, bookmarked: Boolean): Boolean {
        val valid = WebChatIds.normalizeOrNull(sessionId) ?: return false
        return sendJson(buildJsonObject {
            put("type", "webchat:bookmark")
            put("sessionId", valid)
            put("bookmarked", bookmarked)
        })
    }

    fun searchChats(query: String, reqId: String): Boolean {
        return sendJson(buildJsonObject {
            put("type", "webchat:search")
            put("query", query)
            put("reqId", reqId)
            put("limit", 25)
        })
    }

    fun deleteMessage(sessionId: String, messageId: Long, mode: String): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        val cleanMode = when (mode) {
            "rewind" -> "rewind"
            "turn" -> "turn"
            else -> "message"
        }
        return sendJson(buildJsonObject {
            put("type", if (cleanMode == "rewind") "chat:rewind" else "chat:delete-message")
            put("sessionId", valid)
            put("messageId", messageId)
            put("mode", cleanMode)
            put("cleanMemory", true)
        })
    }

    fun cancelWakeup(sessionId: String, wakeupId: Long): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        return sendJson(buildJsonObject {
            put("type", "wakeup:cancel")
            put("sessionId", valid)
            put("wakeupId", wakeupId)
        })
    }

    fun requestCliSessions(): Boolean =
        sendJson(buildJsonObject { put("type", "cli:sessions") })

    fun observeCliSession(sessionId: String): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        if (!WebChatIds.isCliSession(valid)) return false
        return sendJson(buildJsonObject {
            put("type", "session:observe")
            put("sessionId", valid)
        })
    }

    fun unobserveCliSession(sessionId: String): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        if (!WebChatIds.isCliSession(valid)) return false
        return sendJson(buildJsonObject {
            put("type", "session:unobserve")
            put("sessionId", valid)
        })
    }

    fun approveTool(sessionId: String, toolId: String, approved: Boolean, alwaysAllow: Boolean = false): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        return sendJson(buildJsonObject {
            put("type", "tool:approve")
            put("sessionId", valid)
            put("id", toolId)
            put("allowed", approved)
            put("always", alwaysAllow)
            put("addRule", alwaysAllow)
        })
    }

    fun sendChatMessage(
        sessionId: String,
        content: String,
        userName: String,
        speakReply: Boolean,
        attachments: List<ChatAttachment> = emptyList()
    ): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        val images = attachments.filter { it.isImage }
        val files = attachments.filter { !it.isImage }
        return sendJson(buildJsonObject {
            put("type", "chat")
            put("sessionId", valid)
            put("content", content)
            put("userName", userName.ifBlank { "Operator" })
            if (speakReply) put("speakReply", true)
            if (images.isNotEmpty()) {
                put("images", buildJsonArray {
                    images.forEach { img ->
                        add(buildJsonObject {
                            put("mediaType", img.mediaType)
                            put("data", img.base64Data)
                        })
                    }
                })
            }
            if (files.isNotEmpty()) {
                put("files", buildJsonArray {
                    files.forEach { f ->
                        add(buildJsonObject {
                            put("name", f.name)
                            put("mediaType", f.mediaType)
                            put("data", f.base64Data)
                        })
                    }
                })
            }
        })
    }

    fun stopGeneration(sessionId: String): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        return sendJson(buildJsonObject {
            put("type", "chat:stop")
            put("sessionId", valid)
        })
    }

    fun stopChat(sessionId: String) {
        stopGeneration(sessionId)
    }

    fun clearChat(sessionId: String) {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return
        sendJson(buildJsonObject {
            put("type", "chat:clear")
            put("sessionId", valid)
        })
    }

    fun answerAskUser(qid: String, answer: String, sessionId: String? = null) {
        sendJson(buildJsonObject {
            put("type", "ask_user_answer")
            put("qid", qid)
            put("answer", answer)
            WebChatIds.normalizeSessionOrNull(sessionId)?.let { put("sessionId", it) }
        })
    }

    fun sendVoiceAudio(
        audioBase64: String,
        mimeType: String,
        mode: String, // "transcribe" or "call"
        sessionId: String,
        userName: String
    ): Boolean {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        return sendJson(buildJsonObject {
            put("type", "voice")
            put("audio", audioBase64)
            put("mimeType", mimeType)
            put("mode", mode)
            put("sessionId", valid)
            put("userName", userName.ifBlank { "Operator" })
        })
    }

    fun requestTts(text: String) {
        sendJson(buildJsonObject {
            put("type", "voice:tts")
            put("text", text)
        })
    }

    // ── Incoming WS Frame Parser ────────────────────────────────────────────

    private suspend fun handleRawMessage(raw: String) {
        parseRawFrame(raw, json).forEach { _events.emit(it) }
    }

    companion object {
        private val defaultJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }

        private val LEGACY_TOOL_LINE_RE = Regex("^⚙ [\\w.:-]+(, ⚙ [\\w.:-]+)*$")
        private val TOOL_INPUT_KEYS = listOf(
            "query", "q", "url", "path", "command", "cmd",
            "message", "description", "task", "text", "name"
        )
        private val prettyJson = Json { prettyPrint = true }

        internal fun summarizeToolInput(inputEl: JsonElement?): Pair<String, String> {
            if (inputEl == null || inputEl is JsonNull) return "" to ""
            var summary = ""
            var raw = ""
            when (inputEl) {
                is JsonObject -> {
                    for (k in TOOL_INPUT_KEYS) {
                        val v = (inputEl[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                        if (!v.isNullOrEmpty()) {
                            summary = v
                            break
                        }
                    }
                    raw = runCatching { prettyJson.encodeToString(JsonElement.serializer(), inputEl) }
                        .getOrElse { inputEl.toString() }
                    if (summary.isEmpty()) summary = raw
                }
                is JsonPrimitive -> {
                    summary = inputEl.content.trim()
                    raw = summary
                }
                else -> {
                    raw = inputEl.toString()
                    summary = raw
                }
            }
            if (summary.length > 180) summary = summary.take(177) + "…"
            return summary to raw
        }

        private fun parseHistoryTools(m: JsonObject): List<ToolCallEvent> {
            return m["tools"]?.jsonArray?.mapNotNull { tEl ->
                val tObj = tEl as? JsonObject ?: return@mapNotNull null
                val name = tObj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty()) return@mapNotNull null
                val (summary, raw) = summarizeToolInput(tObj["input"])
                ToolCallEvent(name = name, summary = summary, raw = raw, state = "done")
            }.orEmpty()
        }

        private fun groupHistoryMessages(
            rawList: JsonArray?,
            sid: String?,
            busy: Boolean
        ): List<ChatMessage> {
            if (rawList == null) return emptyList()
            val out = mutableListOf<ChatMessage>()
            var activeGroupIdx = -1
            var groupCounter = 0

            fun closeToolGroup() {
                if (activeGroupIdx >= 0 && activeGroupIdx < out.size) {
                    out[activeGroupIdx] = out[activeGroupIdx].copy(isStreaming = false)
                }
                activeGroupIdx = -1
            }

            fun appendToolsToGroup(tools: List<ToolCallEvent>, ts: String?) {
                if (tools.isEmpty()) return
                if (activeGroupIdx >= 0 && activeGroupIdx < out.size) {
                    val existing = out[activeGroupIdx]
                    val mergedCalls = existing.toolCalls + tools
                    out[activeGroupIdx] = existing.copy(
                        toolCalls = mergedCalls,
                        toolsUsed = mergedCalls.map { it.name }.distinct()
                    )
                } else {
                    groupCounter++
                    activeGroupIdx = out.size
                    out.add(
                        ChatMessage(
                            id = "hist-tools-${sid ?: "unknown"}-$groupCounter-${ts ?: groupCounter}",
                            role = "tool_run",
                            text = "",
                            toolsUsed = tools.map { it.name }.distinct(),
                            toolCalls = tools,
                            timestamp = ts,
                            isStreaming = busy
                        )
                    )
                }
            }

            rawList.forEachIndexed { idx, el ->
                val m = el as? JsonObject ?: return@forEachIndexed
                val rawRole = m["role"]?.jsonPrimitive?.contentOrNull ?: "user"
                val text = m["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val ts = m["ts"]?.jsonPrimitive?.contentOrNull
                val dbMessageId = m["id"]?.jsonPrimitive?.longOrNull

                if (rawRole == "notification") {
                    if (text.isNotBlank()) {
                        out.add(
                            ChatMessage(
                                id = "hist-${sid ?: "unknown"}-$idx-${ts ?: idx}",
                                role = "system",
                                text = "📬 $text",
                                timestamp = ts,
                                dbMessageId = dbMessageId
                            )
                        )
                    }
                    return@forEachIndexed
                }

                val role = if (rawRole == "assistant") "assistant" else "user"
                if (role == "user") {
                    closeToolGroup()
                    if (text.isNotBlank()) {
                        out.add(
                            ChatMessage(
                                id = "hist-${sid ?: "unknown"}-$idx-${ts ?: idx}",
                                role = "user",
                                text = text,
                                timestamp = ts,
                                dbMessageId = dbMessageId
                            )
                        )
                    }
                    return@forEachIndexed
                }

                // Assistant entry
                var parsedTools = parseHistoryTools(m)
                var toolsOnly = parsedTools.isNotEmpty() && (m["toolsOnly"]?.jsonPrimitive?.booleanOrNull == true)
                val trimmed = text.trim()
                if (parsedTools.isEmpty() && LEGACY_TOOL_LINE_RE.matches(trimmed)) {
                    parsedTools = trimmed.split(", ").map { part ->
                        ToolCallEvent(name = part.removePrefix("⚙ ").trim(), state = "done")
                    }
                    toolsOnly = true
                }
                if (toolsOnly) {
                    appendToolsToGroup(parsedTools, ts)
                    return@forEachIndexed
                }
                if (trimmed.isEmpty()) {
                    if (parsedTools.isNotEmpty()) appendToolsToGroup(parsedTools, ts)
                    return@forEachIndexed
                }

                // Assistant reply with text: matches web chat.js order (text bubble, then tools if any;
                // or closes the active tool group when a reply has no tools).
                out.add(
                    ChatMessage(
                        id = "hist-${sid ?: "unknown"}-$idx-${ts ?: idx}",
                        role = "assistant",
                        text = text,
                        timestamp = ts,
                        dbMessageId = dbMessageId
                    )
                )
                if (parsedTools.isNotEmpty()) {
                    appendToolsToGroup(parsedTools, ts)
                } else {
                    closeToolGroup()
                }
            }

            if (!busy) closeToolGroup()
            return out
        }

        /**
         * Pure frame parser exposed for unit testing and socket handling.
         * Never invents legacy session IDs — preserves `sessionId` faithfully (null if absent).
         */
        fun parseRawFrame(raw: String, parser: Json = defaultJson): List<WsEvent> {
            val obj = runCatching { parser.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return emptyList()
            val sid = obj["sessionId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

            return when (type) {
                "capabilities" -> {
                    val displayName = obj["agentDisplayName"]?.jsonPrimitive?.contentOrNull
                    listOf(WsEvent.Connected(agentDisplayName = displayName))
                }

                "auth:error" -> listOf(
                    WsEvent.AuthError(
                        error = obj["error"]?.jsonPrimitive?.contentOrNull ?: "Authentication required",
                        code = obj["code"]?.jsonPrimitive?.contentOrNull
                    )
                )

                "webchat:list" -> {
                    val chats = obj["chats"]?.jsonArray?.mapNotNull { el ->
                        runCatching { parser.decodeFromJsonElement<WebChatSummary>(el) }.getOrNull()
                    }?.filter { WebChatIds.isValid(it.sessionId) } ?: emptyList()
                    val deleted = obj["deleted"]?.jsonPrimitive?.contentOrNull
                    val error = obj["error"]?.jsonPrimitive?.contentOrNull
                    listOf(WsEvent.WebChatList(chats = chats, deleted = deleted, error = error))
                }

                "chat:history" -> {
                    val busy = obj["busy"]?.jsonPrimitive?.booleanOrNull ?: false
                    val messages = groupHistoryMessages(obj["messages"]?.jsonArray, sid, busy)
                    val authProfile = obj["authProfile"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    val cliConnected = obj["cliConnected"]?.jsonPrimitive?.booleanOrNull
                    val tasks = parseRunningTasks(obj["tasks"]?.jsonArray)
                    val wakeups = parseWakeups(obj["wakeups"]?.jsonArray, parser)
                    listOf(
                        WsEvent.ChatHistory(
                            sessionId = sid,
                            messages = messages,
                            busy = busy,
                            authProfile = authProfile,
                            cliConnected = cliConnected,
                            tasks = tasks,
                            wakeups = wakeups
                        )
                    )
                }

                "chat:user-message" -> {
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val userName = obj["userName"]?.jsonPrimitive?.contentOrNull
                    if (text.isNotEmpty()) {
                        listOf(WsEvent.ChatUserMessage(sessionId = sid, text = text, userName = userName))
                    } else {
                        emptyList()
                    }
                }

                "chat:start" -> listOf(WsEvent.ChatStart(sid))

                "chat:busy" -> listOf(WsEvent.ChatBusy(sid))

                "chat:delta" -> {
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (text.isNotEmpty()) listOf(WsEvent.ChatDelta(sid, text)) else emptyList()
                }

                "chat:chunk" -> {
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (text.isNotEmpty()) listOf(WsEvent.ChatChunk(sid, text)) else emptyList()
                }

                "chat:thinking" -> {
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (text.isNotEmpty()) listOf(WsEvent.ChatThinking(sid, text)) else emptyList()
                }

                "chat:tool" -> {
                    val tool = obj["tool"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (tool.isNotEmpty()) {
                        val (summary, rawInput) = summarizeToolInput(obj["input"])
                        listOf(WsEvent.ChatTool(sid, tool, inputSummary = summary, inputRaw = rawInput))
                    } else emptyList()
                }

                "chat:status" -> {
                    val out = mutableListOf<WsEvent>()
                    val status = obj["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (status == "ask_user") {
                        parseAskUserPrompt(obj, sid, parser)?.let { out.add(WsEvent.AskUserPrompt(it)) }
                    } else if (status == "ask_user_answered" || status == "ask_user_superseded" || status == "ask_user_cancelled") {
                        out.add(WsEvent.AskUserResolved(obj["qid"]?.jsonPrimitive?.contentOrNull, sid))
                    }
                    out.add(WsEvent.ChatStatus(sid, status, obj))
                    out
                }

                "ask_user" -> {
                    parseAskUserPrompt(obj, sid, parser)?.let { listOf(WsEvent.AskUserPrompt(it)) } ?: emptyList()
                }

                "ask_user_cancelled" -> {
                    listOf(WsEvent.AskUserResolved(obj["qid"]?.jsonPrimitive?.contentOrNull, sid))
                }

                "ask_user_answer_ack" -> {
                    val qid = obj["qid"]?.jsonPrimitive?.contentOrNull
                    val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: true
                    val answer = obj["answer"]?.jsonPrimitive?.contentOrNull
                    val error = obj["error"]?.jsonPrimitive?.contentOrNull
                    listOf(
                        WsEvent.AskUserAck(qid = qid, ok = ok, answer = answer, error = error, sessionId = sid),
                        WsEvent.AskUserResolved(qid = qid, sessionId = sid)
                    )
                }

                "chat:done" -> listOf(
                    WsEvent.ChatDone(
                        sessionId = sid,
                        text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        spokenText = obj["spokenText"]?.jsonPrimitive?.contentOrNull,
                        audioStreamUrl = obj["audioStreamUrl"]?.jsonPrimitive?.contentOrNull,
                        userMessageId = obj["userMessageId"]?.jsonPrimitive?.longOrNull,
                        assistantMessageId = obj["assistantMessageId"]?.jsonPrimitive?.longOrNull,
                        fromPeer = obj["fromPeer"]?.jsonPrimitive?.booleanOrNull ?: false
                    )
                )

                "chat:error" -> listOf(
                    WsEvent.ChatError(
                        sessionId = sid,
                        error = obj["error"]?.jsonPrimitive?.contentOrNull ?: "Unknown error",
                        code = obj["code"]?.jsonPrimitive?.contentOrNull
                    )
                )

                "chat:cleared" -> listOf(WsEvent.ChatCleared(sid))

                "ultra_mode" -> listOf(
                    WsEvent.UltraMode(
                        sessionId = sid,
                        enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: false,
                        error = obj["error"]?.jsonPrimitive?.contentOrNull
                    )
                )

                "effort_mode" -> listOf(
                    WsEvent.EffortMode(
                        sessionId = sid,
                        level = obj["level"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "auto",
                        error = obj["error"]?.jsonPrimitive?.contentOrNull
                    )
                )

                "auth_profile" -> listOf(
                    WsEvent.AuthProfile(
                        sessionId = sid,
                        profile = obj["profile"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "personal",
                        error = obj["error"]?.jsonPrimitive?.contentOrNull
                    )
                )

                "session:wakeups" -> listOf(
                    WsEvent.SessionWakeups(
                        sessionId = sid,
                        wakeups = parseWakeups(obj["wakeups"]?.jsonArray, parser)
                    )
                )

                "webchat:search-results" -> {
                    val reqId = obj["reqId"]?.jsonPrimitive?.contentOrNull
                    val query = obj["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val results = obj["results"]?.jsonArray?.mapNotNull { el ->
                        runCatching { parser.decodeFromJsonElement<ChatSearchHit>(el) }.getOrNull()
                    }?.filter { WebChatIds.isValid(it.sessionId) } ?: emptyList()
                    listOf(WsEvent.WebChatSearchResults(reqId = reqId, query = query, results = results))
                }

                "chat:delete-message:ack" -> {
                    val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
                    val deletedCount = obj["deletedCount"]?.jsonPrimitive?.intOrNull ?: 0
                    val cleanup = obj["memoryCleanup"] as? JsonObject
                    val episodesDeleted = cleanup?.get("episodesDeleted")?.jsonPrimitive?.intOrNull
                        ?: obj["episodesDeleted"]?.jsonPrimitive?.intOrNull ?: 0
                    val factsCleaned = if (cleanup != null) {
                        (cleanup["attributesDeleted"]?.jsonPrimitive?.intOrNull ?: 0) +
                            (cleanup["attributesReverted"]?.jsonPrimitive?.intOrNull ?: 0)
                    } else {
                        obj["factsCleaned"]?.jsonPrimitive?.intOrNull ?: 0
                    }
                    val error = obj["error"]?.jsonPrimitive?.contentOrNull
                    listOf(
                        WsEvent.DeleteMessageAck(
                            ok = ok,
                            sessionId = sid,
                            deletedCount = deletedCount,
                            episodesDeleted = episodesDeleted,
                            factsCleaned = factsCleaned,
                            error = error
                        )
                    )
                }

                "cli:sessions" -> {
                    val online = parseCliSessions(obj["sessions"]?.jsonArray, defaultOnline = true)
                    val offline = parseCliSessions(obj["offlineSessions"]?.jsonArray, defaultOnline = false)
                    listOf(WsEvent.CliSessionsList(online = online, offline = offline))
                }

                "session:observe:ok" -> {
                    if (sid == null) emptyList() else {
                        val active = obj["active"]?.jsonPrimitive?.booleanOrNull ?: false
                        val cliConnected = obj["cliConnected"]?.jsonPrimitive?.booleanOrNull ?: false
                        val approvals = parsePendingApprovals(obj["pendingApprovals"]?.jsonArray, sid)
                        listOf(
                            WsEvent.SessionObserveOk(
                                sessionId = sid,
                                active = active,
                                cliConnected = cliConnected,
                                pendingApprovals = approvals
                            )
                        )
                    }
                }

                "session:observe:error" -> {
                    val error = obj["error"]?.jsonPrimitive?.contentOrNull ?: "Unable to observe CLI session"
                    listOf(WsEvent.SessionObserveError(sessionId = sid, error = error))
                }

                "cli:status" -> {
                    if (sid == null) emptyList() else {
                        val connected = obj["cliConnected"]?.jsonPrimitive?.booleanOrNull ?: false
                        listOf(WsEvent.CliStatus(sessionId = sid, cliConnected = connected))
                    }
                }

                "tool:awaiting-approval" -> {
                    val approvalId = obj["id"]?.jsonPrimitive?.contentOrNull
                        ?: obj["toolId"]?.jsonPrimitive?.contentOrNull
                    if (approvalId.isNullOrBlank()) emptyList() else {
                        val approval = PendingToolApproval(
                            id = approvalId,
                            name = obj["name"]?.jsonPrimitive?.contentOrNull
                                ?: obj["tool"]?.jsonPrimitive?.contentOrNull ?: "tool",
                            summary = obj["summary"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            dangerous = obj["dangerous"]?.jsonPrimitive?.booleanOrNull ?: false,
                            sessionId = sid
                        )
                        listOf(WsEvent.ToolAwaitingApproval(sessionId = sid, approval = approval))
                    }
                }

                "tool:approval-resolved", "tool:resolved" -> {
                    val toolId = obj["id"]?.jsonPrimitive?.contentOrNull
                        ?: obj["toolId"]?.jsonPrimitive?.contentOrNull
                    listOf(WsEvent.ToolApprovalResolved(sessionId = sid, toolId = toolId))
                }

                "voice:transcribing" -> listOf(WsEvent.VoiceTranscribing(sid))

                "voice:transcription" -> listOf(
                    WsEvent.VoiceTranscription(obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                )

                "voice:user-text" -> listOf(
                    WsEvent.VoiceUserText(sid, obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                )

                "voice:thinking" -> listOf(WsEvent.VoiceThinking(sid))

                "voice:delta" -> listOf(
                    WsEvent.VoiceDelta(sid, obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                )

                "voice:tool" -> listOf(
                    WsEvent.VoiceTool(sid, obj["tool"]?.jsonPrimitive?.contentOrNull.orEmpty())
                )

                "voice:response" -> listOf(
                    WsEvent.VoiceResponse(
                        sessionId = sid,
                        text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        audioStreamUrl = obj["audioStreamUrl"]?.jsonPrimitive?.contentOrNull,
                        audioBase64 = obj["audio"]?.jsonPrimitive?.contentOrNull,
                        audioMime = obj["audioMime"]?.jsonPrimitive?.contentOrNull
                    )
                )

                "voice:audio_stream" -> {
                    val url = obj["streamUrl"]?.jsonPrimitive?.contentOrNull
                    if (!url.isNullOrBlank()) listOf(WsEvent.VoiceAudioStream(url)) else emptyList()
                }

                "voice:error" -> listOf(
                    WsEvent.VoiceError(obj["error"]?.jsonPrimitive?.contentOrNull ?: "Voice error")
                )

                "graph:event" -> listOf(WsEvent.GraphEvent(obj))

                else -> {
                    if (type.startsWith("subagent:")) {
                        parseSubagentEvent(type, obj, sid)?.let { listOf(it) } ?: emptyList()
                    } else {
                        emptyList()
                    }
                }
            }
        }

        private fun parseWakeups(arr: JsonArray?, parser: Json): List<PendingWakeup> {
            if (arr == null) return emptyList()
            return arr.mapNotNull { el ->
                runCatching { parser.decodeFromJsonElement<PendingWakeup>(el) }.getOrNull()
            }
        }

        private fun parseRunningTasks(arr: JsonArray?): List<SubagentWorkerState> {
            if (arr == null) return emptyList()
            return arr.mapNotNull { el ->
                val t = el as? JsonObject ?: return@mapNotNull null
                val taskId = t["taskId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val task = t["task"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val model = t["model"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val join = t["join"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val startedAt = t["startedAt"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
                SubagentWorkerState(
                    taskId = taskId,
                    task = task,
                    model = model,
                    join = join,
                    phase = "running",
                    statusText = "working",
                    startedAtMs = startedAt
                )
            }
        }

        private fun parseCliSessions(arr: JsonArray?, defaultOnline: Boolean): List<CliSessionSummary> {
            if (arr == null) return emptyList()
            return arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val sessionId = o["sessionId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                if (!WebChatIds.isCliSession(sessionId)) return@mapNotNull null
                val project = o["project"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val title = o["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: project.ifBlank { sessionId }
                CliSessionSummary(
                    sessionId = sessionId,
                    title = title,
                    project = project,
                    branch = o["branch"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    cwd = o["cwd"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    os = o["os"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    clientKind = o["clientKind"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "code",
                    online = o["online"]?.jsonPrimitive?.booleanOrNull ?: defaultOnline,
                    busy = o["busy"]?.jsonPrimitive?.booleanOrNull ?: false,
                    authProfile = o["authProfile"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "personal",
                    updated = o["updated"]?.jsonPrimitive?.contentOrNull
                )
            }
        }

        private fun parsePendingApprovals(arr: JsonArray?, sessionId: String?): List<PendingToolApproval> {
            if (arr == null) return emptyList()
            return arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: o["toolId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                PendingToolApproval(
                    id = id,
                    name = o["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "tool",
                    summary = o["summary"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    dangerous = o["dangerous"]?.jsonPrimitive?.booleanOrNull ?: false,
                    sessionId = o["sessionId"]?.jsonPrimitive?.contentOrNull ?: sessionId
                )
            }
        }

        private fun parseSubagentEvent(eventType: String, obj: JsonObject, sid: String?): WsEvent.SubagentEvent? {
            val taskId = obj["taskId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            val tool = obj["tool"]?.jsonPrimitive?.contentOrNull
                ?: obj["toolName"]?.jsonPrimitive?.contentOrNull
            val (inputSummary, _) = summarizeToolInput(obj["input"])
            val detail = obj["detail"]?.jsonPrimitive?.contentOrNull
                ?: obj["message"]?.jsonPrimitive?.contentOrNull
                ?: inputSummary.takeIf { it.isNotBlank() }
                ?: obj["text"]?.jsonPrimitive?.contentOrNull
                ?: run {
                    val bytes = obj["bytes"]?.jsonPrimitive?.longOrNull ?: obj["toolBytes"]?.jsonPrimitive?.longOrNull
                    if (bytes != null && bytes > 0) "${(bytes / 1024L).coerceAtLeast(1L)}KB" else null
                }
            val durationMs = obj["durationMs"]?.jsonPrimitive?.longOrNull
                ?: obj["elapsed"]?.jsonPrimitive?.doubleOrNull?.let { (it * 1000.0).toLong() }
            val outcome = obj["outcome"]?.jsonPrimitive?.contentOrNull
                ?: obj["status"]?.jsonPrimitive?.contentOrNull
                ?: when {
                    obj["cancelled"]?.jsonPrimitive?.booleanOrNull == true -> "cancelled"
                    obj["timedOut"]?.jsonPrimitive?.booleanOrNull == true -> "timed_out"
                    else -> null
                }
            val tokens = obj["tokens"]?.jsonPrimitive?.intOrNull
                ?: obj["thinking"]?.jsonPrimitive?.intOrNull
            return WsEvent.SubagentEvent(
                sessionId = sid,
                eventType = eventType,
                taskId = taskId,
                task = obj["task"]?.jsonPrimitive?.contentOrNull,
                model = obj["model"]?.jsonPrimitive?.contentOrNull,
                join = obj["join"]?.jsonPrimitive?.contentOrNull,
                iteration = obj["iteration"]?.jsonPrimitive?.intOrNull,
                maxIter = obj["maxIter"]?.jsonPrimitive?.intOrNull,
                tool = tool,
                detail = detail,
                snippet = obj["snippet"]?.jsonPrimitive?.contentOrNull,
                tokens = tokens,
                durationMs = durationMs,
                error = obj["error"]?.jsonPrimitive?.contentOrNull,
                outcome = outcome
            )
        }

        private fun parseAskUserPrompt(obj: JsonObject, sid: String?, parser: Json): PendingAskUser? {
            val qid = obj["qid"]?.jsonPrimitive?.contentOrNull
            val question = obj["question"]?.jsonPrimitive?.contentOrNull
            if (qid.isNullOrBlank() || question.isNullOrBlank()) return null
            val mode = obj["mode"]?.jsonPrimitive?.contentOrNull ?: "single"
            val options = obj["options"]?.jsonArray?.mapNotNull { o ->
                runCatching { parser.decodeFromJsonElement<AskUserOption>(o) }.getOrNull()
            } ?: emptyList()
            return PendingAskUser(
                qid = qid,
                question = question,
                mode = mode,
                options = options,
                sessionId = sid
            )
        }
    }
}
