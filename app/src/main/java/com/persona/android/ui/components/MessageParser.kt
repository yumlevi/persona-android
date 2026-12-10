package com.persona.android.ui.components

import com.persona.android.model.MessageSegment
import com.persona.android.model.ParsedWidget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Splits a Persona assistant message into ordered Markdown segments, inline ```widget JSON cards,
 * streaming widget placeholders (so partial JSON never flashes raw while streaming),
 * and [[artifact:id@version]] markers.
 */
object MessageParser {

    const val LOADING_WIDGET_TYPE = "__loading__"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    // Allow optional trailing spaces after ```widget and handle CRLF or LF line endings
    private val widgetRegex = Regex("```widget[ \\t]*\\r?\\n([\\s\\S]*?)\\r?\\n```")
    private val unclosedWidgetRegex = Regex("```widget[ \\t]*(?:\\r?\\n([\\s\\S]*))?$")
    private val artifactRegex = Regex("\\[\\[artifact:([a-zA-Z0-9_-]+)(?:@(\\d+))?\\]\\]")

    fun parse(raw: String, isStreaming: Boolean = false): List<MessageSegment> {
        if (raw.isBlank()) return emptyList()
        val result = mutableListOf<MessageSegment>()
        var cursor = 0

        for (match in widgetRegex.findAll(raw)) {
            if (match.range.first > cursor) {
                appendTextAndArtifacts(raw.substring(cursor, match.range.first), result)
            }
            val body = match.groupValues[1].trim()
            val parsed = parseWidgetJson(body)

            if (parsed != null) {
                result += MessageSegment.WidgetBlock(parsed)
            } else {
                result += MessageSegment.MarkdownText(match.value)
            }
            cursor = match.range.last + 1
        }

        if (cursor < raw.length) {
            val remainder = raw.substring(cursor)
            val unclosed = if (isStreaming) unclosedWidgetRegex.find(remainder) else null
            if (unclosed != null) {
                if (unclosed.range.first > 0) {
                    appendTextAndArtifacts(remainder.substring(0, unclosed.range.first), result)
                }
                val partialBody = unclosed.groupValues.getOrNull(1).orEmpty()
                val titleHint = extractTitleHint(partialBody) ?: "Loading widget…"
                result += MessageSegment.WidgetBlock(
                    ParsedWidget(
                        type = LOADING_WIDGET_TYPE,
                        title = titleHint,
                        source = "",
                        raw = JsonObject(emptyMap())
                    )
                )
            } else {
                appendTextAndArtifacts(remainder, result)
            }
        }
        return result
    }

    private fun parseWidgetJson(body: String): ParsedWidget? {
        return runCatching {
            val obj = json.parseToJsonElement(body).jsonObject
            ParsedWidget(
                type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "Widget",
                source = obj["source"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                raw = obj
            )
        }.getOrNull()
    }

    private fun extractTitleHint(partial: String): String? {
        val m = Regex("\"title\"\\s*:\\s*\"([^\"]+)\"").find(partial) ?: return null
        return m.groupValues[1].takeIf { it.isNotBlank() }
    }

    private fun appendTextAndArtifacts(chunk: String, out: MutableList<MessageSegment>) {
        var idx = 0
        for (match in artifactRegex.findAll(chunk)) {
            if (match.range.first > idx) {
                val sub = chunk.substring(idx, match.range.first).trim()
                if (sub.isNotEmpty()) out += MessageSegment.MarkdownText(sub)
            }
            val id = match.groupValues[1]
            val version = match.groupValues.getOrNull(2)?.toIntOrNull()
            out += MessageSegment.ArtifactCard(artifactId = id, version = version)
            idx = match.range.last + 1
        }
        if (idx < chunk.length) {
            val tail = chunk.substring(idx).trim()
            if (tail.isNotEmpty()) out += MessageSegment.MarkdownText(tail)
        }
    }
}
