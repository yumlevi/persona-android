package com.persona.android.ui.components

import com.persona.android.model.MessageSegment
import com.persona.android.model.ParsedWidget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Splits a Persona assistant message into ordered Markdown segments, inline ```widget JSON cards,
 * streaming widget placeholders (so partial JSON never flashes raw while streaming),
 * and [[artifact:id@version]] markers.
 */
object MessageParser {

    const val LOADING_WIDGET_TYPE = "__loading__"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    // Allow optional trailing spaces after ```widget and handle CRLF, LF, or EOF-closed fences
    private val widgetRegex = Regex("```widget[ \\t]*\\r?\\n([\\s\\S]*?)\\r?\\n```[ \\t]*(?=\\r?\\n|$)")
    private val unclosedWidgetRegex = Regex("```widget[ \\t]*(?:\\r?\\n([\\s\\S]*))?$")
    private val artifactRegex = Regex("\\[\\[artifact:([a-zA-Z0-9_-]{1,64})(?:@(\\d{1,4}))?\\]\\]")
    private val spokenPairRegex = Regex("<spoken\\b[^>]*>[\\s\\S]*?</spoken>", RegexOption.IGNORE_CASE)
    private val spokenUnclosedRegex = Regex("<spoken\\b[^>]*>[\\s\\S]*$", RegexOption.IGNORE_CASE)
    private val spokenPartialOpenRegex = Regex("<s(?:p(?:o(?:k(?:e(?:n)?)?)?)?)?$", RegexOption.IGNORE_CASE)
    private val spokenOrphanCloseRegex = Regex("</spoken>", RegexOption.IGNORE_CASE)
    private val excessiveNewlinesRegex = Regex("\\n{3,}")

    /**
     * Strips `<spoken>...</spoken>` TTS-only blocks outside markdown code spans and fenced code
     * blocks (parity with `_stripSpokenTags` in `/app/static/scripts/chat.js`).
     * When [isStreaming] is true, also hides an unclosed trailing `<spoken>...` block or an
     * in-progress `<spok` opening tag so raw XML never flashes during streaming.
     */
    fun stripSpokenTags(text: String, isStreaming: Boolean = false): String {
        if (text.isEmpty()) return text
        val lower = text.lowercase()
        val hasSpoken = lower.contains("<spoken") || lower.contains("</spoken") ||
            (isStreaming && spokenPartialOpenRegex.containsMatchIn(text))
        if (!hasSpoken) return text

        data class Seg(val code: Boolean, val text: String)
        val segments = mutableListOf<Seg>()
        var i = 0
        var plainStart = 0
        val n = text.length

        while (i < n) {
            if (text[i] == '`') {
                var ticks = 0
                while (i + ticks < n && text[i + ticks] == '`') ticks++
                val atLineStart = i == 0 || text[i - 1] == '\n'
                if (ticks >= 3 && atLineStart) {
                    val fence = "`".repeat(ticks)
                    val closeRe = Regex("\\r?\\n${Regex.escape(fence)}[ \\t]*(?=\\r?\\n|$)")
                    val m = closeRe.find(text, startIndex = i + ticks)
                    if (i > plainStart) segments += Seg(false, text.substring(plainStart, i))
                    val end = if (m != null) m.range.last + 1 else n
                    segments += Seg(true, text.substring(i, end))
                    i = end
                    plainStart = i
                    continue
                }
                val delim = "`".repeat(ticks)
                var closeIdx = text.indexOf(delim, startIndex = i + ticks)
                while (closeIdx != -1 && (
                        (closeIdx > 0 && text[closeIdx - 1] == '`') ||
                            (closeIdx + ticks < n && text[closeIdx + ticks] == '`')
                        )
                ) {
                    closeIdx = text.indexOf(delim, startIndex = closeIdx + 1)
                }
                if (closeIdx != -1 && !text.substring(i + ticks, closeIdx).contains("\n\n")) {
                    if (i > plainStart) segments += Seg(false, text.substring(plainStart, i))
                    val end = closeIdx + ticks
                    segments += Seg(true, text.substring(i, end))
                    i = end
                    plainStart = i
                    continue
                }
                i += ticks
                continue
            }
            i++
        }
        if (plainStart < n) segments += Seg(false, text.substring(plainStart))

        val sb = StringBuilder(text.length)
        var cutRest = false
        for ((idx, seg) in segments.withIndex()) {
            if (cutRest) break
            if (seg.code) {
                sb.append(seg.text)
                continue
            }
            var chunk = spokenPairRegex.replace(seg.text, "")
            chunk = spokenOrphanCloseRegex.replace(chunk, "")
            if (spokenUnclosedRegex.containsMatchIn(chunk)) {
                chunk = spokenUnclosedRegex.replace(chunk, "")
                cutRest = true
            } else if (isStreaming && idx == segments.lastIndex && spokenPartialOpenRegex.containsMatchIn(chunk)) {
                chunk = spokenPartialOpenRegex.replace(chunk, "")
                cutRest = true
            }
            sb.append(chunk)
        }
        return excessiveNewlinesRegex.replace(sb.toString(), "\n\n").trimEnd()
    }

    fun parse(raw: String, isStreaming: Boolean = false): List<MessageSegment> {
        if (raw.isBlank()) return emptyList()
        val cleaned = stripSpokenTags(raw, isStreaming = isStreaming)
        if (cleaned.isBlank()) return emptyList()

        val result = mutableListOf<MessageSegment>()
        var cursor = 0

        for (match in widgetRegex.findAll(cleaned)) {
            if (match.range.first > cursor) {
                appendTextAndArtifacts(cleaned.substring(cursor, match.range.first), result)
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

        if (cursor < cleaned.length) {
            val remainder = cleaned.substring(cursor)
            val unclosed = unclosedWidgetRegex.find(remainder)
            if (unclosed != null) {
                if (unclosed.range.first > 0) {
                    appendTextAndArtifacts(remainder.substring(0, unclosed.range.first), result)
                }
                val partialBody = unclosed.groupValues.getOrNull(1).orEmpty().trim()
                if (isStreaming) {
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
                    // Unclosed widget fence after turn ended: try parsing complete JSON if present,
                    // otherwise degrade cleanly to markdown code block instead of crashing or losing text.
                    val recovered = parseWidgetJson(partialBody)
                    if (recovered != null) {
                        result += MessageSegment.WidgetBlock(recovered)
                    } else {
                        appendTextAndArtifacts(unclosed.value, result)
                    }
                }
            } else {
                appendTextAndArtifacts(remainder, result)
            }
        }
        return result
    }

    private fun parseWidgetJson(body: String): ParsedWidget? {
        if (body.isBlank()) return null
        return runCatching {
            val element = json.parseToJsonElement(body)
            val obj = element as? JsonObject ?: return null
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
