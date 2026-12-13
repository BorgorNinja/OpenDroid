package dev.opendroid.app.ui.markdown

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.opendroid.app.ui.theme.LocalOcPalette
import dev.opendroid.app.ui.theme.MonoStyle

/**
 * Small GitHub-flavored-Markdown block renderer for chat text.
 *
 * Scope (v1): fenced code blocks (horizontal scroll, copy button), headings,
 * lists (bullet + numbered), paragraphs, inline `code`, **bold**, *italic*,
 * and links (rendered accent-coloured; tapping is out of scope for v1).
 * Tool output and diffs are never markdown-parsed — they render as plain
 * monospace. While a part is still streaming the caller can pass
 * `finished = false` to render plain text (avoids reparse churn per delta).
 */
@Composable
fun SimpleMarkdown(
    text: String,
    modifier: Modifier = Modifier,
    finished: Boolean = true,
) {
    if (!finished) {
        Text(text = text, style = MaterialTheme.typography.bodyLarge, modifier = modifier)
        return
    }
    val palette = LocalOcPalette.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        parseBlocks(text).forEach { block ->
            when (block) {
                is Block.Code -> CodeBlock(block)
                is Block.Heading -> Text(
                    text = inline(block.text, palette.accent, palette.layer2),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.headlineSmall
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    },
                )
                is Block.ListItem -> Row {
                    Text(
                        text = if (block.number != null) "${block.number}." else "•",
                        style = MaterialTheme.typography.bodyLarge,
                        color = palette.textMuted,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Text(
                        text = inline(block.text, palette.accent, palette.layer2),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                is Block.Paragraph -> Text(
                    text = inline(block.text, palette.accent, palette.layer2),
                    style = MaterialTheme.typography.bodyLarge,
                )
                is Block.Quote -> Text(
                    text = inline(block.text, palette.accent, palette.layer2),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(palette.layer2)
                        .padding(10.dp),
                )
            }
        }
    }
}

@Composable
private fun CodeBlock(block: Block.Code) {
    val palette = LocalOcPalette.current
    val context = LocalContext.current
    var copied by remember(block.code) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(palette.codeBg)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = block.language.ifBlank { "code" },
                style = MonoStyle,
                color = palette.textFaint,
            )
            IconButton(onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("code", block.code))
                copied = true
            }) {
                if (copied) {
                    Icon(Icons.Filled.Check, contentDescription = "Copied", tint = palette.success)
                } else {
                    Text("Copy", style = MaterialTheme.typography.labelSmall, color = palette.textMuted)
                }
            }
        }
        Text(
            text = block.code,
            style = MonoStyle,
            color = palette.textBase,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        )
    }
}

private sealed interface Block {
    data class Code(val language: String, val code: String) : Block
    data class Heading(val level: Int, val text: String) : Block
    data class ListItem(val number: Int?, val text: String) : Block
    data class Paragraph(val text: String) : Block
    data class Quote(val text: String) : Block
}

private fun parseBlocks(markdown: String): List<Block> {
    val out = mutableListOf<Block>()
    val lines = markdown.lines()
    var i = 0
    val paragraph = StringBuilder()
    fun flushParagraph() {
        if (paragraph.isNotBlank()) {
            out += Block.Paragraph(paragraph.toString().trim())
            paragraph.clear()
        }
    }
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.startsWith("```") -> {
                flushParagraph()
                val language = trimmed.removePrefix("```").trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    code.appendLine(lines[i])
                    i++
                }
                out += Block.Code(language, code.toString().trimEnd('\n'))
            }
            trimmed.startsWith("# ") || trimmed.startsWith("## ") || trimmed.startsWith("### ") ||
                trimmed.startsWith("#### ") -> {
                flushParagraph()
                val level = trimmed.takeWhile { it == '#' }.length
                out += Block.Heading(level, trimmed.removePrefix("#".repeat(level)).trim())
            }
            trimmed.startsWith("> ") -> {
                flushParagraph()
                out += Block.Quote(trimmed.removePrefix("> ").trim())
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                flushParagraph()
                out += Block.ListItem(null, trimmed.drop(2).trim())
            }
            Regex("^\\d+\\.\\s").containsMatchIn(trimmed) -> {
                flushParagraph()
                val number = trimmed.takeWhile { it.isDigit() }.toIntOrNull()
                out += Block.ListItem(number, trimmed.substringAfter('.').trim())
            }
            trimmed.isBlank() -> flushParagraph()
            else -> {
                if (paragraph.isNotEmpty()) paragraph.append("\n")
                paragraph.append(trimmed)
            }
        }
        i++
    }
    flushParagraph()
    return out
}

/** Inline `code`, **bold**, *italic*, [links](url) — deliberately simple. */
private fun inline(
    text: String,
    accent: androidx.compose.ui.graphics.Color,
    codeBg: androidx.compose.ui.graphics.Color,
): AnnotatedString =
    buildAnnotatedString {
        var rest = text
        while (rest.isNotEmpty()) {
            val nextCode = rest.indexOf('`')
            val nextBold = rest.indexOf("**")
            val nextLink = rest.indexOf('[')
            val candidates = listOfNotNull(
                if (nextCode >= 0) nextCode to "code" else null,
                if (nextBold >= 0) nextBold to "bold" else null,
                if (nextLink >= 0) nextLink to "link" else null,
            )
            if (candidates.isEmpty()) {
                append(rest)
                break
            }
            val (index, kind) = candidates.minBy { it.first }
            append(rest.substring(0, index))
            rest = rest.substring(index)
            when (kind) {
                "code" -> {
                    val end = rest.indexOf('`', 1)
                    if (end == -1) { append(rest); break }
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) {
                        append(rest.substring(1, end))
                    }
                    rest = rest.substring(end + 1)
                }
                "bold" -> {
                    val end = rest.indexOf("**", 2)
                    if (end == -1) { append(rest); break }
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(rest.substring(2, end))
                    }
                    rest = rest.substring(end + 2)
                }
                else -> {
                    val close = rest.indexOf("](")
                    val endParen = if (close >= 0) rest.indexOf(')', close) else -1
                    if (close == -1 || endParen == -1) { append(rest); break }
                    withStyle(SpanStyle(color = accent, fontWeight = FontWeight.Medium)) {
                        append(rest.substring(1, close))
                    }
                    rest = rest.substring(endParen + 1)
                }
            }
        }
    }
