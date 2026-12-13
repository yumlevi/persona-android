package com.persona.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.persona.android.ui.theme.LocalLumina
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder

/**
 * Lightweight Compose Markdown renderer supporting fenced code blocks (including unclosed
 * fences while streaming, with one-tap Copy), headings, bullet & numbered lists, blockquotes,
 * GFM pipe tables (with inline formatting & safe column padding), images (`![alt](url)` and
 * relative `/workspace/...` paths when [serverUrl] is supplied), clickable `[label](url)` links
 * and bare URLs, inline `code`, **bold**, *italic*, and ~~strikethrough~~.
 */
@Composable
fun MarkdownTextBlock(
    markdown: String,
    modifier: Modifier = Modifier,
    serverUrl: String = ""
) {
    val lu = LocalLumina.current
    val uriHandler = LocalUriHandler.current
    val blocks = remember(markdown) { parseBlocks(markdown) }

    SelectionContainer(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEach { block ->
                when (block) {
                    is MdBlock.Code -> CodeBlockCard(lang = block.lang, code = block.code)
                    is MdBlock.Table -> MarkdownTableBlock(
                        headers = block.headers,
                        rows = block.rows,
                        uriHandler = uriHandler
                    )
                    is MdBlock.Image -> {
                        val resolvedUrl = resolveImageUrl(block.url, serverUrl)
                        if (resolvedUrl != null) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                AsyncImage(
                                    model = resolvedUrl,
                                    contentDescription = block.alt.ifBlank { "Image" },
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 80.dp, max = 320.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0x660A0A10))
                                        .border(1.dp, lu.border, RoundedCornerShape(12.dp))
                                        .clickable {
                                            runCatching { uriHandler.openUri(resolvedUrl) }
                                        }
                                )
                                if (block.alt.isNotBlank()) {
                                    Text(
                                        text = block.alt,
                                        fontSize = 11.5.sp,
                                        color = lu.muted
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = block.alt.ifBlank { block.url },
                                fontSize = 13.sp,
                                color = lu.muted
                            )
                        }
                    }
                    is MdBlock.Prose -> {
                        val lines = block.text.lines()
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            lines.forEach { rawLine ->
                                val trimmed = rawLine.trimStart()
                                val numbered = numberedListRegex.matchEntire(trimmed)
                                when {
                                    trimmed.isEmpty() -> Spacer(Modifier.height(3.dp))
                                    trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                                        HorizontalDivider(
                                            color = lu.borderStrong,
                                            modifier = Modifier.padding(vertical = 4.dp)
                                        )
                                    }
                                    trimmed.startsWith("#### ") -> Text(
                                        text = parseInlineStyles(trimmed.removePrefix("#### "), lu.text, lu.accentCyan, lu.accent, uriHandler),
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                    trimmed.startsWith("### ") -> Text(
                                        text = parseInlineStyles(trimmed.removePrefix("### "), lu.text, lu.accentCyan, lu.accent, uriHandler),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                    trimmed.startsWith("## ") -> Text(
                                        text = parseInlineStyles(trimmed.removePrefix("## "), lu.text, lu.accentCyan, lu.accent, uriHandler),
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                    trimmed.startsWith("# ") -> Text(
                                        text = parseInlineStyles(trimmed.removePrefix("# "), lu.text, lu.accentCyan, lu.accent, uriHandler),
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                    trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ") -> {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text("•", color = lu.muted, fontSize = 15.sp)
                                            Text(
                                                text = parseInlineStyles(trimmed.drop(2), lu.text, lu.accentCyan, lu.accent, uriHandler),
                                                fontSize = 15.sp,
                                                lineHeight = 22.sp,
                                                color = lu.text,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                    numbered != null -> {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text("${numbered.groupValues[1]}.", color = lu.muted, fontSize = 14.5.sp)
                                            Text(
                                                text = parseInlineStyles(numbered.groupValues[2], lu.text, lu.accentCyan, lu.accent, uriHandler),
                                                fontSize = 15.sp,
                                                lineHeight = 22.sp,
                                                color = lu.text,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                    trimmed.startsWith(">") -> {
                                        val quoteBody = trimmed.removePrefix(">").trimStart()
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(Color(0x0DFFFFFF), RoundedCornerShape(6.dp))
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .width(2.5.dp)
                                                    .heightIn(min = 18.dp)
                                                    .background(lu.accent.copy(alpha = 0.65f), RoundedCornerShape(2.dp))
                                            )
                                            Text(
                                                text = parseInlineStyles(quoteBody, lu.soft, lu.accentCyan, lu.accent, uriHandler),
                                                fontSize = 14.sp,
                                                lineHeight = 20.sp,
                                                fontStyle = FontStyle.Italic,
                                                color = lu.soft,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                    else -> Text(
                                        text = parseInlineStyles(rawLine, lu.text, lu.accentCyan, lu.accent, uriHandler),
                                        fontSize = 15.sp,
                                        lineHeight = 22.sp,
                                        color = lu.text
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CodeBlockCard(lang: String, code: String) {
    val lu = LocalLumina.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copied by remember(code) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xAD0A0A0F))
            .border(1.dp, lu.border, RoundedCornerShape(10.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0x0FFFFFFF))
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = lang.ifBlank { "code" },
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                color = lu.muted,
                modifier = Modifier.weight(1f)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                        scope.launch {
                            delay(1600L)
                            copied = false
                        }
                    }
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = "Copy code",
                    tint = if (copied) lu.success else lu.muted,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = if (copied) "Copied" else "Copy",
                    fontSize = 11.sp,
                    color = if (copied) lu.success else lu.muted
                )
            }
        }
        Text(
            text = code,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 17.5.sp,
            color = Color(0xFFE6E7F2),
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(12.dp)
        )
    }
}

@Composable
private fun MarkdownTableBlock(
    headers: List<String>,
    rows: List<List<String>>,
    uriHandler: androidx.compose.ui.platform.UriHandler
) {
    val lu = LocalLumina.current
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
    if (colCount <= 0) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0x9E0A0A0F))
            .border(1.dp, lu.border, RoundedCornerShape(10.dp))
            .horizontalScroll(rememberScrollState())
    ) {
        Row(
            modifier = Modifier
                .background(Color(0x12FFFFFF))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            for (c in 0 until colCount) {
                val cell = headers.getOrElse(c) { "" }
                Text(
                    text = parseInlineStyles(cell, Color.White, lu.accentCyan, lu.accent, uriHandler),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.widthIn(min = 76.dp, max = 200.dp)
                )
            }
        }
        rows.forEach { row ->
            HorizontalDivider(color = lu.border)
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                for (c in 0 until colCount) {
                    val cell = row.getOrElse(c) { "" }
                    Text(
                        text = parseInlineStyles(cell, lu.soft, lu.accentCyan, lu.accent, uriHandler),
                        fontSize = 12.5.sp,
                        color = lu.soft,
                        modifier = Modifier.widthIn(min = 76.dp, max = 200.dp)
                    )
                }
            }
        }
    }
}

private sealed class MdBlock {
    data class Prose(val text: String) : MdBlock()
    data class Code(val lang: String, val code: String) : MdBlock()
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock()
    data class Image(val alt: String, val url: String) : MdBlock()
}

private val numberedListRegex = Regex("^(\\d+)\\.\\s+(.*)$")
private val imageLineRegex = Regex("^!\\[([^\\]]*)\\]\\(([^\\s)]+)\\)$")
private val tableSeparatorRegex = Regex("^\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?$")

private fun resolveImageUrl(rawUrl: String, serverUrl: String): String? {
    val clean = rawUrl.trim()
    if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
        return clean
    }
    val base = serverUrl.trim().trimEnd('/')
    if (base.isEmpty()) return null
    return when {
        clean.startsWith("/workspace/") -> {
            val rel = clean.removePrefix("/workspace/").trimStart('/')
            val encodedPath = rel.split("/").joinToString("/") { seg ->
                runCatching { URLEncoder.encode(seg, "UTF-8").replace("+", "%20") }.getOrDefault(seg)
            }
            "$base/files/$encodedPath"
        }
        clean.startsWith("/") -> "$base$clean"
        else -> null
    }
}

private fun parseBlocks(src: String): List<MdBlock> {
    val out = mutableListOf<MdBlock>()
    val lines = src.replace("\r\n", "\n").lines()
    val proseBuf = mutableListOf<String>()
    var i = 0

    fun flushProse() {
        val text = proseBuf.joinToString("\n").trim()
        if (text.isNotEmpty()) out += MdBlock.Prose(text)
        proseBuf.clear()
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        // Fenced code block (handles unclosed fences cleanly while streaming and 3+ backticks)
        if (trimmed.startsWith("```")) {
            flushProse()
            var ticks = 0
            while (ticks < trimmed.length && trimmed[ticks] == '`') ticks++
            val closingFence = "`".repeat(ticks)
            val lang = trimmed.substring(ticks).trim()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size) {
                val t = lines[i].trim()
                if (t.startsWith(closingFence) && t.all { it == '`' }) break
                codeLines += lines[i]
                i++
            }
            if (i < lines.size) i++ // consume closing fence
            out += MdBlock.Code(lang = lang, code = codeLines.joinToString("\n").trimEnd())
            continue
        }

        // Standalone image line ![alt](https://... or /workspace/...)
        val imgMatch = imageLineRegex.matchEntire(trimmed)
        if (imgMatch != null) {
            flushProse()
            out += MdBlock.Image(alt = imgMatch.groupValues[1], url = imgMatch.groupValues[2])
            i++
            continue
        }

        // GFM pipe table: header row + separator row + 0+ data rows
        if (line.contains('|') && i + 1 < lines.size && isTableSeparator(lines[i + 1])) {
            val headers = splitTableRow(line)
            if (headers.isNotEmpty() && headers.any { it.isNotBlank() }) {
                flushProse()
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) {
                    rows += splitTableRow(lines[i])
                    i++
                }
                out += MdBlock.Table(headers = headers, rows = rows)
                continue
            }
        }

        proseBuf += line
        i++
    }
    flushProse()
    return out
}

private fun isTableSeparator(line: String): Boolean {
    val trimmed = line.trim()
    if (!trimmed.contains('|') || !trimmed.contains('-')) return false
    return tableSeparatorRegex.matches(trimmed)
}

private fun splitTableRow(line: String): List<String> {
    val stripped = line.trim().removePrefix("|").removeSuffix("|")
    val cells = mutableListOf<String>()
    val cur = StringBuilder()
    var i = 0
    while (i < stripped.length) {
        val ch = stripped[i]
        if (ch == '\\' && i + 1 < stripped.length && stripped[i + 1] == '|') {
            cur.append('|')
            i += 2
        } else if (ch == '|') {
            cells += cur.toString().trim()
            cur.setLength(0)
            i++
        } else {
            cur.append(ch)
            i++
        }
    }
    cells += cur.toString().trim()
    return cells
}

private val inlineTokenRegex = Regex(
    "(`[^`]+`|\\[([^\\]]+)\\]\\((https?://[^\\s)]+)\\)|\\*\\*(.+?)\\*\\*|~~(.+?)~~|\\*(?!\\s)([^*]+?)(?<!\\s)\\*|(https?://[^\\s<>()\"']+))"
)

private fun parseInlineStyles(
    line: String,
    baseColor: Color,
    codeColor: Color,
    linkColor: Color,
    uriHandler: androidx.compose.ui.platform.UriHandler
): AnnotatedString {
    if (line.isEmpty()) return AnnotatedString("")
    return buildAnnotatedString {
        var idx = 0
        for (m in inlineTokenRegex.findAll(line)) {
            if (m.range.first > idx) {
                append(line.substring(idx, m.range.first))
            }
            val token = m.value
            when {
                token.startsWith("`") && token.endsWith("`") && token.length >= 2 -> {
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            color = codeColor,
                            background = Color(0x16FFFFFF),
                            fontSize = 13.sp
                        )
                    )
                    append(" ${token.substring(1, token.length - 1)} ")
                    pop()
                }
                token.startsWith("[") && m.groupValues[3].isNotEmpty() -> {
                    val label = m.groupValues[2]
                    val url = m.groupValues[3]
                    val link = LinkAnnotation.Url(
                        url = url,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = linkColor,
                                textDecoration = TextDecoration.Underline,
                                fontWeight = FontWeight.Medium
                            )
                        ),
                        linkInteractionListener = {
                            runCatching { uriHandler.openUri(url) }
                        }
                    )
                    pushLink(link)
                    append(label)
                    pop()
                }
                token.startsWith("**") && token.endsWith("**") && token.length > 4 -> {
                    val inner = m.groupValues[4]
                    pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Color.White))
                    appendNestedInlineCode(inner, codeColor)
                    pop()
                }
                token.startsWith("~~") && token.endsWith("~~") && token.length > 4 -> {
                    val inner = m.groupValues[5]
                    pushStyle(
                        SpanStyle(
                            textDecoration = TextDecoration.LineThrough,
                            color = baseColor.copy(alpha = 0.72f)
                        )
                    )
                    append(inner)
                    pop()
                }
                token.startsWith("*") && token.endsWith("*") && token.length > 2 -> {
                    val inner = m.groupValues[6]
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic, color = baseColor))
                    appendNestedInlineCode(inner, codeColor)
                    pop()
                }
                m.groupValues[7].isNotEmpty() -> {
                    val rawUrl = m.groupValues[7]
                    val trimmedUrl = rawUrl.trimEnd('.', ',', ';', ':', '!', '?')
                    val trailing = rawUrl.substring(trimmedUrl.length)
                    val link = LinkAnnotation.Url(
                        url = trimmedUrl,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = linkColor,
                                textDecoration = TextDecoration.Underline
                            )
                        ),
                        linkInteractionListener = {
                            runCatching { uriHandler.openUri(trimmedUrl) }
                        }
                    )
                    pushLink(link)
                    append(trimmedUrl)
                    pop()
                    if (trailing.isNotEmpty()) append(trailing)
                }
                else -> append(token)
            }
            idx = m.range.last + 1
        }
        if (idx < line.length) append(line.substring(idx))
    }
}

private val nestedCodeRegex = Regex("`([^`]+)`")

private fun AnnotatedString.Builder.appendNestedInlineCode(text: String, codeColor: Color) {
    if (!text.contains('`')) {
        append(text)
        return
    }
    var pos = 0
    for (m in nestedCodeRegex.findAll(text)) {
        if (m.range.first > pos) append(text.substring(pos, m.range.first))
        pushStyle(
            SpanStyle(
                fontFamily = FontFamily.Monospace,
                color = codeColor,
                background = Color(0x16FFFFFF),
                fontSize = 13.sp
            )
        )
        append(" ${m.groupValues[1]} ")
        pop()
        pos = m.range.last + 1
    }
    if (pos < text.length) append(text.substring(pos))
}
