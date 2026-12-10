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

/**
 * Lightweight Compose Markdown renderer supporting fenced code blocks (including unclosed
 * fences while streaming, with one-tap Copy), headings, bullet & numbered lists, markdown tables,
 * images (`![alt](url)`), clickable `[label](url)` links, inline `code`, **bold**, and *italic*.
 */
@Composable
fun MarkdownTextBlock(
    markdown: String,
    modifier: Modifier = Modifier
) {
    val lu = LocalLumina.current
    val uriHandler = LocalUriHandler.current
    val blocks = remember(markdown) { parseBlocks(markdown) }

    SelectionContainer(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEach { block ->
                when (block) {
                    is MdBlock.Code -> CodeBlockCard(lang = block.lang, code = block.code)
                    is MdBlock.Table -> MarkdownTableBlock(headers = block.headers, rows = block.rows)
                    is MdBlock.Image -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AsyncImage(
                                model = block.url,
                                contentDescription = block.alt.ifBlank { "Image" },
                                contentScale = ContentScale.FillWidth,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 80.dp, max = 320.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0x660A0A10))
                                    .border(1.dp, lu.border, RoundedCornerShape(12.dp))
                                    .clickable {
                                        runCatching { uriHandler.openUri(block.url) }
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
                                    trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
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
                                    trimmed.startsWith("> ") -> {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(Color(0x0DFFFFFF), RoundedCornerShape(6.dp))
                                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            Text(
                                                text = parseInlineStyles(trimmed.removePrefix("> "), lu.soft, lu.accentCyan, lu.accent, uriHandler),
                                                fontSize = 14.sp,
                                                lineHeight = 20.sp,
                                                fontStyle = FontStyle.Italic,
                                                color = lu.soft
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
private fun MarkdownTableBlock(headers: List<String>, rows: List<List<String>>) {
    val lu = LocalLumina.current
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
            headers.forEach { cell ->
                Text(
                    text = cell,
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
                row.forEach { cell ->
                    Text(
                        text = cell,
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
private val imageLineRegex = Regex("^!\\[([^\\]]*)\\]\\((https?://[^\\s)]+)\\)$")
private val tableSeparatorRegex = Regex("^\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)+\\|?$")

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

        // Fenced code block (handles unclosed fences cleanly while streaming)
        if (trimmed.startsWith("```")) {
            flushProse()
            val lang = trimmed.removePrefix("```").trim()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines += lines[i]
                i++
            }
            if (i < lines.size) i++ // consume closing ```
            out += MdBlock.Code(lang = lang, code = codeLines.joinToString("\n").trimEnd())
            continue
        }

        // Standalone image line ![alt](https://...)
        val imgMatch = imageLineRegex.matchEntire(trimmed)
        if (imgMatch != null) {
            flushProse()
            out += MdBlock.Image(alt = imgMatch.groupValues[1], url = imgMatch.groupValues[2])
            i++
            continue
        }

        // Markdown table: header row + separator row + 1+ data rows
        if (line.contains('|') && i + 1 < lines.size && tableSeparatorRegex.matches(lines[i + 1].trim())) {
            flushProse()
            val headers = splitTableRow(line)
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) {
                rows += splitTableRow(lines[i])
                i++
            }
            if (headers.isNotEmpty()) {
                out += MdBlock.Table(headers = headers, rows = rows)
            }
            continue
        }

        proseBuf += line
        i++
    }
    flushProse()
    return out
}

private fun splitTableRow(line: String): List<String> {
    return line.trim()
        .removePrefix("|")
        .removeSuffix("|")
        .split('|')
        .map { it.trim() }
}

private val inlineTokenRegex = Regex(
    "(`[^`]+`|\\[([^\\]]+)\\]\\((https?://[^\\s)]+)\\)|\\*\\*[^*]+\\*\\*|\\*[^*]+\\*)"
)

private fun parseInlineStyles(
    line: String,
    baseColor: Color,
    codeColor: Color,
    linkColor: Color,
    uriHandler: androidx.compose.ui.platform.UriHandler
): AnnotatedString {
    return buildAnnotatedString {
        var idx = 0
        for (m in inlineTokenRegex.findAll(line)) {
            if (m.range.first > idx) {
                append(line.substring(idx, m.range.first))
            }
            val token = m.value
            when {
                token.startsWith("`") && token.endsWith("`") -> {
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            color = codeColor,
                            background = Color(0x16FFFFFF),
                            fontSize = 13.sp
                        )
                    )
                    append(" ${token.drop(1).dropLast(1)} ")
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
                token.startsWith("**") && token.endsWith("**") -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Color.White))
                    append(token.drop(2).dropLast(2))
                    pop()
                }
                token.startsWith("*") && token.endsWith("*") -> {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic, color = baseColor))
                    append(token.drop(1).dropLast(1))
                    pop()
                }
            }
            idx = m.range.last + 1
        }
        if (idx < line.length) append(line.substring(idx))
    }
}
