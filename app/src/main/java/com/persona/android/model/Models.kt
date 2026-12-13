package com.persona.android.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.security.SecureRandom

/**
 * Shared validation and generator for Persona web chat session IDs.
 * Matches server regex `^web:chat:([a-z0-9][a-z0-9-]{5,39}) in `/app/gateways/web/chat-sessions.js`.
 */
object WebChatIds {
    val REGEX: Regex = Regex("^web:chat:([a-z0-9][a-z0-9-]{5,39})$")
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
    private val random = SecureRandom()

    fun isValid(sessionId: String?): Boolean {
        if (sessionId.isNullOrBlank()) return false
        return REGEX.matches(sessionId)
    }

    fun isCliSession(sessionId: String?): Boolean = sessionId?.startsWith("cli:") == true

    fun isSupportedSession(sessionId: String?): Boolean = isValid(sessionId) || isCliSession(sessionId)

    fun normalizeOrNull(sessionId: String?): String? {
        val trimmed = sessionId?.trim() ?: return null
        return if (isValid(trimmed)) trimmed else null
    }

    fun normalizeSessionOrNull(sessionId: String?): String? {
        val trimmed = sessionId?.trim() ?: return null
        return if (isSupportedSession(trimmed)) trimmed else null
    }

    /** Generates a fresh `web:chat:<12-char-lowercase-alnum>` session ID. */
    fun generate(): String {
        val sb = StringBuilder("web:chat:")
        repeat(12) {
            sb.append(ALPHABET[random.nextInt(ALPHABET.length)])
        }
        return sb.toString()
    }
}

/**
 * Lumina prism visual states matching /app/static/scripts/lumina.js and lumina-shaders.js.
 */
enum class PrismState {
    IDLE,
    THINKING,
    TOOL,
    STREAMING,
    LEARNING
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    AUTH_REQUIRED
}

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    val rememberMe: Boolean = true
)

@Serializable
data class LoginResponse(
    val ok: Boolean = false,
    val user: String? = null,
    val role: String? = null,
    val rememberMe: Boolean = false,
    val error: String? = null,
    val wizardNeeded: Boolean = false,
    val userGraphSlug: String? = null
)

@Serializable
data class AuthCheckResponse(
    val authenticated: Boolean = false,
    val needsAuth: Boolean = true,
    val role: String? = null,
    val username: String? = null,
    val hasWebappUsers: Boolean = false
)

@Serializable
data class WsTokenResponse(
    val token: String = ""
)

@Serializable
data class PendingWakeup(
    val id: Long,
    val fireAt: Long = 0L,
    val reason: String = "",
    val created: Long = 0L
)

@Serializable
data class WebChatSummary(
    val sessionId: String,
    val title: String = "New chat",
    val created: String? = null,
    val updated: String? = null,
    val messages: Int = 0,
    val busy: Boolean = false,
    val ultra: Boolean = false,
    val bookmarked: Boolean = false,
    val bookmarkedAt: String? = null,
    val authProfile: String = "personal", // "personal" | "work"
    val waiting: Boolean = false,
    val wakeups: List<PendingWakeup> = emptyList()
)

@Serializable
data class ChatSearchHit(
    val sessionId: String,
    val title: String = "New chat",
    val snippet: String = "",
    val role: String? = null,
    val bookmarked: Boolean = false,
    val updated: String? = null,
    val matchCount: Int = 1
)

data class SubagentWorkerState(
    val taskId: String,
    val task: String,
    val model: String = "",
    val join: String? = null,
    val phase: String = "running", // "running" | "thinking" | "tool" | "done" | "error"
    val statusText: String = "starting",
    val startedAtMs: Long = System.currentTimeMillis(),
    val finishedAtMs: Long? = null,
    val recentLogs: List<String> = emptyList()
)

data class CliSessionSummary(
    val sessionId: String,
    val title: String,
    val project: String = "",
    val branch: String = "",
    val cwd: String = "",
    val os: String = "",
    val clientKind: String = "code",
    val online: Boolean = false,
    val busy: Boolean = false,
    val authProfile: String = "personal",
    val updated: String? = null
)

data class PendingToolApproval(
    val id: String,
    val name: String,
    val summary: String = "",
    val dangerous: Boolean = false,
    val sessionId: String? = null
)

data class ChatAttachment(
    val name: String,
    val mediaType: String,
    val base64Data: String,
    val isImage: Boolean = mediaType.startsWith("image/")
)

data class ToolCallEvent(
    val name: String,
    val summary: String = "",
    val raw: String = "",
    val state: String = "done", // "calling" | "running" | "progress" | "done"
    val bytes: Long? = null,
    val durationMs: Long? = null
)

data class ChatMessage(
    val id: String,
    val role: String, // "user" | "assistant" | "system" | "tool_run"
    val text: String,
    val thinking: String = "",
    val toolsUsed: List<String> = emptyList(),
    val toolCalls: List<ToolCallEvent> = emptyList(),
    val timestamp: String? = null,
    val isStreaming: Boolean = false,
    val audioStreamUrl: String? = null,
    val spokenText: String? = null,
    val imagePreviews: List<String> = emptyList(),
    val dbMessageId: Long? = null
)

@Serializable
data class AskUserOption(
    val label: String,
    val description: String? = null
)

data class PendingAskUser(
    val qid: String,
    val question: String,
    val mode: String = "single", // "single" | "multi" | "open"
    val options: List<AskUserOption> = emptyList(),
    val sessionId: String? = null
)

/**
 * Parsed inline ```widget fenced JSON payload from Persona replies.
 * Supports: stats, bar, donut, line, table, entities, confirm.
 */
data class ParsedWidget(
    val type: String,
    val title: String,
    val source: String,
    val raw: JsonObject
)

sealed class MessageSegment {
    data class MarkdownText(val text: String) : MessageSegment()
    data class WidgetBlock(val widget: ParsedWidget) : MessageSegment()
    data class ArtifactCard(val artifactId: String, val version: Int?) : MessageSegment()
}

sealed class WsEvent {
    data class Connected(val agentDisplayName: String? = null) : WsEvent()
    data class Disconnected(val reason: String? = null) : WsEvent()
    data class AuthError(val error: String, val code: String? = null) : WsEvent()
    data class ChatHistory(
        val sessionId: String?,
        val messages: List<ChatMessage>,
        val busy: Boolean = false,
        val authProfile: String? = null,
        val cliConnected: Boolean? = null,
        val tasks: List<SubagentWorkerState> = emptyList(),
        val wakeups: List<PendingWakeup> = emptyList()
    ) : WsEvent()
    data class WebChatList(
        val chats: List<WebChatSummary>,
        val deleted: String? = null,
        val error: String? = null
    ) : WsEvent()
    data class ChatUserMessage(
        val sessionId: String?,
        val text: String,
        val userName: String? = null
    ) : WsEvent()
    data class ChatStart(val sessionId: String?) : WsEvent()
    data class ChatBusy(val sessionId: String?) : WsEvent()
    data class ChatDelta(val sessionId: String?, val text: String) : WsEvent()
    data class ChatChunk(val sessionId: String?, val text: String) : WsEvent()
    data class ChatThinking(val sessionId: String?, val text: String) : WsEvent()
    data class ChatTool(
        val sessionId: String?,
        val tool: String,
        val inputSummary: String = "",
        val inputRaw: String = ""
    ) : WsEvent()
    data class ChatStatus(val sessionId: String?, val status: String, val raw: JsonObject) : WsEvent()
    data class ChatDone(
        val sessionId: String?,
        val text: String,
        val spokenText: String? = null,
        val audioStreamUrl: String? = null,
        val userMessageId: Long? = null,
        val assistantMessageId: Long? = null,
        val fromPeer: Boolean = false
    ) : WsEvent()
    data class ChatError(val sessionId: String?, val error: String, val code: String? = null) : WsEvent()
    data class ChatCleared(val sessionId: String?) : WsEvent()
    data class UltraMode(val sessionId: String?, val enabled: Boolean, val error: String? = null) : WsEvent()
    data class EffortMode(val sessionId: String?, val level: String, val error: String? = null) : WsEvent()
    data class AuthProfile(val sessionId: String?, val profile: String, val error: String? = null) : WsEvent()
    data class SessionWakeups(val sessionId: String?, val wakeups: List<PendingWakeup>) : WsEvent()
    data class WebChatSearchResults(
        val reqId: String?,
        val query: String,
        val results: List<ChatSearchHit>
    ) : WsEvent()
    data class DeleteMessageAck(
        val ok: Boolean,
        val sessionId: String?,
        val deletedCount: Int = 0,
        val episodesDeleted: Int = 0,
        val factsCleaned: Int = 0,
        val error: String? = null
    ) : WsEvent()
    data class SubagentEvent(
        val sessionId: String?,
        val eventType: String,
        val taskId: String,
        val task: String? = null,
        val model: String? = null,
        val join: String? = null,
        val iteration: Int? = null,
        val maxIter: Int? = null,
        val tool: String? = null,
        val detail: String? = null,
        val snippet: String? = null,
        val tokens: Int? = null,
        val durationMs: Long? = null,
        val error: String? = null,
        val outcome: String? = null
    ) : WsEvent()
    data class CliSessionsList(
        val online: List<CliSessionSummary>,
        val offline: List<CliSessionSummary>
    ) : WsEvent()
    data class SessionObserveOk(
        val sessionId: String,
        val active: Boolean,
        val cliConnected: Boolean,
        val pendingApprovals: List<PendingToolApproval>
    ) : WsEvent()
    data class SessionObserveError(
        val sessionId: String?,
        val error: String
    ) : WsEvent()
    data class CliStatus(
        val sessionId: String,
        val cliConnected: Boolean
    ) : WsEvent()
    data class ToolAwaitingApproval(
        val sessionId: String?,
        val approval: PendingToolApproval
    ) : WsEvent()
    data class ToolApprovalResolved(
        val sessionId: String?,
        val toolId: String?
    ) : WsEvent()
    data class VoiceTranscribing(val sessionId: String?) : WsEvent()
    data class VoiceTranscription(val text: String) : WsEvent()
    data class VoiceUserText(val sessionId: String?, val text: String) : WsEvent()
    data class VoiceThinking(val sessionId: String?) : WsEvent()
    data class VoiceDelta(val sessionId: String?, val text: String) : WsEvent()
    data class VoiceTool(val sessionId: String?, val tool: String) : WsEvent()
    data class VoiceResponse(
        val sessionId: String?,
        val text: String,
        val audioStreamUrl: String? = null,
        val audioBase64: String? = null,
        val audioMime: String? = null
    ) : WsEvent()
    data class VoiceAudioStream(val streamUrl: String) : WsEvent()
    data class VoiceError(val error: String) : WsEvent()
    data class GraphEvent(val raw: JsonObject) : WsEvent()
    data class AskUserPrompt(val prompt: PendingAskUser) : WsEvent()
    data class AskUserResolved(val qid: String?, val sessionId: String? = null) : WsEvent()
    data class AskUserAck(
        val qid: String?,
        val ok: Boolean,
        val answer: String? = null,
        val error: String? = null,
        val sessionId: String? = null
    ) : WsEvent()
}
