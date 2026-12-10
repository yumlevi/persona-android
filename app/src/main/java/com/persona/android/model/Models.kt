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

    fun normalizeOrNull(sessionId: String?): String? {
        val trimmed = sessionId?.trim() ?: return null
        return if (isValid(trimmed)) trimmed else null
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
data class WebChatSummary(
    val sessionId: String,
    val title: String = "New chat",
    val created: String? = null,
    val updated: String? = null,
    val messages: Int = 0,
    val busy: Boolean = false,
    val ultra: Boolean = false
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
    val imagePreviews: List<String> = emptyList()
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
        val busy: Boolean = false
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
        val audioStreamUrl: String? = null
    ) : WsEvent()
    data class ChatError(val sessionId: String?, val error: String, val code: String? = null) : WsEvent()
    data class ChatCleared(val sessionId: String?) : WsEvent()
    data class UltraMode(val sessionId: String?, val enabled: Boolean, val error: String? = null) : WsEvent()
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
