package dev.huecoder.md3agent.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.huecoder.md3agent.ui.markdown.CalloutKind
import dev.huecoder.md3agent.ui.markdown.InlineSyntax
import dev.huecoder.md3agent.ui.markdown.MarkdownBlock
import dev.huecoder.md3agent.ui.markdown.MarkdownBlocks
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

@Composable
fun DesktopMarkdown(markdown: String, modifier: Modifier = Modifier) {
    val prepared = remember(markdown) {
        InlineSyntax.prepare(markdown)
    }
    val blocks = remember(prepared.markdown) { MarkdownBlocks.split(prepared.markdown) }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            RenderMarkdownBlock(block)
        }
        if (prepared.footnotes.isNotEmpty()) {
            HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
            prepared.footnotes.forEach { fn ->
                SelectionContainer {
                    Text(
                        text = "[${fn.number}] ${fn.markdown}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun RenderMarkdownBlock(block: MarkdownBlock) {
    when (block) {
        is MarkdownBlock.Text -> RenderPlainMarkdown(block.markdown)
        is MarkdownBlock.Callout -> CalloutCard(block)
        is MarkdownBlock.Details -> DetailsCard(block)
        is MarkdownBlock.Pictures -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.pictures.forEach { pic ->
                Text(
                    text = "[Изображение: ${pic.description.ifBlank { pic.url }}]",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        is MarkdownBlock.Media -> Text(
            text = "[Медиа: ${block.item.location}]",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun CalloutCard(block: MarkdownBlock.Callout) {
    val accent = when (block.kind) {
        CalloutKind.WARNING, CalloutKind.CAUTION -> MaterialTheme.colorScheme.error
        CalloutKind.TIP, CalloutKind.SUCCESS -> Color(0xFF4CAF50)
        CalloutKind.NOTE, CalloutKind.INFO -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.tertiary
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.width(4.dp).background(accent).padding(vertical = 20.dp))
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = block.title?.takeIf { it.isNotBlank() } ?: block.type.replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.labelLarge,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                )
                block.body.forEach { RenderMarkdownBlock(it) }
            }
        }
    }
}

@Composable
private fun DetailsCard(block: MarkdownBlock.Details) {
    var expanded by remember(block.start) { mutableStateOf(block.isOpen) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "${if (expanded) "▼" else "▶"} ${block.summary ?: "Подробности"}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { expanded = !expanded },
            )
            if (expanded) {
                block.body.forEach { RenderMarkdownBlock(it) }
            }
        }
    }
}

private sealed interface SimpleMdNode {
    data class Heading(val level: Int, val text: String) : SimpleMdNode
    data class Paragraph(val text: String) : SimpleMdNode
    data class CodeBlock(val language: String, val code: String) : SimpleMdNode
    data class Quote(val text: String) : SimpleMdNode
    data class BulletItem(val text: String) : SimpleMdNode
    data class NumberedItem(val number: String, val text: String) : SimpleMdNode
    data class Table(val headers: List<String>, val rows: List<List<String>>) : SimpleMdNode
    data object Divider : SimpleMdNode
}

@Composable
private fun RenderPlainMarkdown(text: String) {
    val nodes = remember(text) { parseSimpleBlocks(text) }
    val codeBg = MaterialTheme.colorScheme.surfaceContainerLowest
    val linkColor = MaterialTheme.colorScheme.primary
    val highlightBg = MaterialTheme.colorScheme.tertiaryContainer

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        nodes.forEach { node ->
            when (node) {
                is SimpleMdNode.Heading -> {
                    val style: TextStyle = when (node.level) {
                        1 -> MaterialTheme.typography.headlineSmall
                        2 -> MaterialTheme.typography.titleLarge
                        3 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    SelectionContainer {
                        Text(
                            text = formatInline(node.text, codeBg, linkColor, highlightBg),
                            style = style.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }
                is SimpleMdNode.Paragraph -> SelectionContainer {
                    Text(
                        text = formatInline(node.text, codeBg, linkColor, highlightBg),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                is SimpleMdNode.CodeBlock -> CodeBlockCard(node.language, node.code)
                is SimpleMdNode.Quote -> Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text("│ ", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        SelectionContainer {
                            Text(
                                text = formatInline(node.text, codeBg, linkColor, highlightBg),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                is SimpleMdNode.BulletItem -> Row(modifier = Modifier.fillMaxWidth().padding(start = 6.dp)) {
                    Text("•  ", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                    SelectionContainer {
                        Text(
                            text = formatInline(node.text, codeBg, linkColor, highlightBg),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                is SimpleMdNode.NumberedItem -> Row(modifier = Modifier.fillMaxWidth().padding(start = 6.dp)) {
                    Text("${node.number}. ", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    SelectionContainer {
                        Text(
                            text = formatInline(node.text, codeBg, linkColor, highlightBg),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                is SimpleMdNode.Table -> MarkdownTable(node, codeBg, linkColor, highlightBg)
                SimpleMdNode.Divider -> HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            }
        }
    }
}

@Composable
private fun CodeBlockCard(language: String, code: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = language.ifBlank { "код" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                )
                IconButton(
                    onClick = {
                        runCatching {
                            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(code), null)
                        }
                    },
                    modifier = Modifier.size(24.dp),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Копировать код", modifier = Modifier.size(14.dp))
                }
            }
            Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(10.dp)) {
                SelectionContainer {
                    Text(
                        text = code,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownTable(
    table: SimpleMdNode.Table,
    codeBg: Color,
    linkColor: Color,
    highlightBg: Color,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                table.headers.forEach { cell ->
                    Text(
                        text = formatInline(cell, codeBg, linkColor, highlightBg),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.width(160.dp),
                    )
                }
            }
            HorizontalDivider()
            table.rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    table.headers.indices.forEach { idx ->
                        val cell = row.getOrElse(idx) { "" }
                        SelectionContainer {
                            Text(
                                text = formatInline(cell, codeBg, linkColor, highlightBg),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.width(160.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.*)$""")
private val BULLET_REGEX = Regex("""^\s*[-*+]\s+(.*)$""")
private val NUMBERED_REGEX = Regex("""^\s*(\d+)[.)]\s+(.*)$""")
private val HR_REGEX = Regex("""^\s*(?:-{3,}|\*{3,}|_{3,})\s*$""")
private val TABLE_SEP_REGEX = Regex("""^\s*\|?(?:\s*:?-+:?\s*\|)+\s*:?-+:?\s*\|?\s*$""")

private fun parseSimpleBlocks(markdown: String): List<SimpleMdNode> {
    val lines = markdown.replace("\r\n", "\n").split('\n')
    val out = mutableListOf<SimpleMdNode>()
    val paragraph = mutableListOf<String>()
    var i = 0

    fun flushParagraph() {
        if (paragraph.isNotEmpty()) {
            out += SimpleMdNode.Paragraph(paragraph.joinToString("\n"))
            paragraph.clear()
        }
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trimStart()
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            flushParagraph()
            val marker = if (trimmed.startsWith("```")) "```" else "~~~"
            val lang = trimmed.removePrefix(marker).trim()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trimStart().startsWith(marker)) {
                codeLines += lines[i]
                i++
            }
            if (i < lines.size) i++
            out += SimpleMdNode.CodeBlock(lang, codeLines.joinToString("\n"))
            continue
        }

        if (line.isBlank()) {
            flushParagraph()
            i++
            continue
        }

        if (HR_REGEX.matches(line)) {
            flushParagraph()
            out += SimpleMdNode.Divider
            i++
            continue
        }

        HEADING_REGEX.matchEntire(line)?.let { m ->
            flushParagraph()
            out += SimpleMdNode.Heading(m.groupValues[1].length, m.groupValues[2].trim())
            i++
            continue
        }

        if (line.contains('|') && i + 1 < lines.size && TABLE_SEP_REGEX.matches(lines[i + 1])) {
            flushParagraph()
            val headers = splitTableRow(line)
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) {
                rows += splitTableRow(lines[i])
                i++
            }
            out += SimpleMdNode.Table(headers, rows)
            continue
        }

        if (trimmed.startsWith(">")) {
            flushParagraph()
            val quoteLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                quoteLines += lines[i].trimStart().removePrefix(">").removePrefix(" ")
                i++
            }
            out += SimpleMdNode.Quote(quoteLines.joinToString("\n"))
            continue
        }

        BULLET_REGEX.matchEntire(line)?.let { m ->
            flushParagraph()
            out += SimpleMdNode.BulletItem(m.groupValues[1])
            i++
            continue
        }

        NUMBERED_REGEX.matchEntire(line)?.let { m ->
            flushParagraph()
            out += SimpleMdNode.NumberedItem(m.groupValues[1], m.groupValues[2])
            i++
            continue
        }

        paragraph += line
        i++
    }
    flushParagraph()
    return out
}

private fun splitTableRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

private fun formatInline(
    raw: String,
    codeBg: Color,
    linkColor: Color,
    highlightBg: Color,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < raw.length) {
        val ch = raw[i]
        val fn = InlineSyntax.footnoteNumber(ch)
        if (fn != null) {
            pushStyle(SpanStyle(color = linkColor, fontSize = 10.sp))
            append("[$fn]")
            pop()
            i++
            continue
        }
        if (ch == InlineSyntax.HIGHLIGHT_OPEN) {
            val end = raw.indexOf(InlineSyntax.HIGHLIGHT_CLOSE, i + 1)
            if (end > i) {
                pushStyle(SpanStyle(background = highlightBg))
                append(raw.substring(i + 1, end))
                pop()
                i = end + 1
                continue
            }
        }
        if (ch == '`') {
            val end = raw.indexOf('`', i + 1)
            if (end > i) {
                pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg))
                append(raw.substring(i + 1, end))
                pop()
                i = end + 1
                continue
            }
        }
        if (raw.startsWith("**", i)) {
            val end = raw.indexOf("**", i + 2)
            if (end > i) {
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                append(raw.substring(i + 2, end))
                pop()
                i = end + 2
                continue
            }
        }
        if (raw.startsWith("~~", i)) {
            val end = raw.indexOf("~~", i + 2)
            if (end > i) {
                pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                append(raw.substring(i + 2, end))
                pop()
                i = end + 2
                continue
            }
        }
        if (ch == '*' && i + 1 < raw.length && raw[i + 1] != ' ') {
            val end = raw.indexOf('*', i + 1)
            if (end > i + 1) {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(raw.substring(i + 1, end))
                pop()
                i = end + 1
                continue
            }
        }
        if (ch == '[') {
            val closeBracket = raw.indexOf(']', i + 1)
            if (closeBracket > i && closeBracket + 1 < raw.length && raw[closeBracket + 1] == '(') {
                val closeParen = raw.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    pushStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
                    append(raw.substring(i + 1, closeBracket))
                    pop()
                    i = closeParen + 1
                    continue
                }
            }
        }
        append(ch)
        i++
    }
}
