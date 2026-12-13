package com.pennywiseai.tracker.presentation.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pennywiseai.tracker.ui.theme.Spacing

internal sealed interface ChatMarkdownBlock {
    data class Heading(val level: Int, val text: String) : ChatMarkdownBlock
    data class ListItem(val marker: String, val text: String, val indentLevel: Int) : ChatMarkdownBlock
    data class CodeBlock(val code: String) : ChatMarkdownBlock
    data class Paragraph(val text: String) : ChatMarkdownBlock
}

/**
 * Normalizes common HTML tags, entities, and `<think>` blocks emitted by local
 * LLMs into clean Markdown/plain text while leaving math comparisons untouched.
 */
internal fun normalizeChatMarkup(raw: String): String {
    if (raw.isEmpty()) return ""
    var text = raw.replace("\r\n", "\n")

    // Strip model reasoning blocks (<think>...</think> or trailing unclosed <think>... while streaming)
    text = THINK_CLOSED_REGEX.replace(text, "")
    text = THINK_OPEN_REGEX.replace(text, "")

    // Convert semantic HTML formatting to Markdown before stripping unknown tags
    text = PRE_REGEX.replace(text) { "\n```\n${it.groupValues[1].trim()}\n```\n" }
    text = BR_REGEX.replace(text, "\n")
    text = P_OPEN_REGEX.replace(text, "\n")
    text = P_CLOSE_REGEX.replace(text, "\n\n")
    text = STRONG_REGEX.replace(text) { "**${it.groupValues[1].trim()}**" }
    text = EM_REGEX.replace(text) { "*${it.groupValues[1].trim()}*" }
    text = CODE_TAG_REGEX.replace(text) { "`${it.groupValues[1].trim()}`" }
    text = HEADING_TAG_REGEX.replace(text) { match ->
        val level = match.groupValues[1].toIntOrNull()?.coerceIn(1, 6) ?: 2
        "\n${"#".repeat(level)} ${match.groupValues[2].trim()}\n"
    }
    text = LI_REGEX.replace(text) { "\n- ${it.groupValues[1].trim()}" }
    text = LIST_CONTAINER_REGEX.replace(text, "\n")

    // Strip any remaining HTML tags (only matching `<tag...>` starting with a letter or `/letter`)
    text = GENERIC_HTML_TAG_REGEX.replace(text, "")

    // Decode common HTML entities
    text = text
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")

    // Collapse excessive blank lines
    text = EXCESS_NEWLINES_REGEX.replace(text, "\n\n").trim()
    return text
}

internal fun parseMarkdownBlocks(normalized: String): List<ChatMarkdownBlock> {
    if (normalized.isBlank()) return emptyList()
    val lines = normalized.lines()
    val blocks = mutableListOf<ChatMarkdownBlock>()
    val paragraphLines = mutableListOf<String>()
    val codeLines = mutableListOf<String>()
    var inCodeBlock = false

    fun flushParagraph() {
        if (paragraphLines.isNotEmpty()) {
            blocks += ChatMarkdownBlock.Paragraph(paragraphLines.joinToString("\n"))
            paragraphLines.clear()
        }
    }

    for (line in lines) {
        val trimmedStart = line.trimStart()
        if (trimmedStart.startsWith("```")) {
            if (inCodeBlock) {
                blocks += ChatMarkdownBlock.CodeBlock(codeLines.joinToString("\n"))
                codeLines.clear()
                inCodeBlock = false
            } else {
                flushParagraph()
                inCodeBlock = true
            }
            continue
        }
        if (inCodeBlock) {
            codeLines += line
            continue
        }

        if (line.isBlank()) {
            flushParagraph()
            continue
        }

        val headingMatch = MD_HEADING_REGEX.matchEntire(trimmedStart)
        if (headingMatch != null) {
            flushParagraph()
            blocks += ChatMarkdownBlock.Heading(
                level = headingMatch.groupValues[1].length,
                text = headingMatch.groupValues[2].trim()
            )
            continue
        }

        val unorderedMatch = MD_UNORDERED_REGEX.matchEntire(line)
        if (unorderedMatch != null) {
            flushParagraph()
            val indent = unorderedMatch.groupValues[1].length / 2
            blocks += ChatMarkdownBlock.ListItem(
                marker = "•",
                text = unorderedMatch.groupValues[2].trim(),
                indentLevel = indent.coerceAtMost(3)
            )
            continue
        }

        val orderedMatch = MD_ORDERED_REGEX.matchEntire(line)
        if (orderedMatch != null) {
            flushParagraph()
            val indent = orderedMatch.groupValues[1].length / 2
            blocks += ChatMarkdownBlock.ListItem(
                marker = "${orderedMatch.groupValues[2]}.",
                text = orderedMatch.groupValues[3].trim(),
                indentLevel = indent.coerceAtMost(3)
            )
            continue
        }

        paragraphLines += line
    }

    if (inCodeBlock && codeLines.isNotEmpty()) {
        blocks += ChatMarkdownBlock.CodeBlock(codeLines.joinToString("\n"))
    }
    flushParagraph()
    return blocks
}

internal fun parseInlineMarkdown(
    text: String,
    codeBackground: Color,
    linkColor: Color
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val len = text.length
    while (i < len) {
        // Inline code `...`
        if (text[i] == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                val startIdx = length
                append(text.substring(i + 1, end))
                addStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBackground
                    ),
                    startIdx,
                    length
                )
                i = end + 1
                continue
            }
        }

        // Bold+italic ***...***
        if (text.startsWith("***", i)) {
            val end = text.indexOf("***", i + 3)
            if (end > i + 3) {
                val inner = parseInlineMarkdown(text.substring(i + 3, end), codeBackground, linkColor)
                val startIdx = length
                append(inner)
                addStyle(
                    SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic),
                    startIdx,
                    length
                )
                i = end + 3
                continue
            }
        }

        // Bold **...** or __...__
        if (text.startsWith("**", i) || text.startsWith("__", i)) {
            val delimiter = text.substring(i, i + 2)
            val end = text.indexOf(delimiter, i + 2)
            if (end > i + 2) {
                val inner = parseInlineMarkdown(text.substring(i + 2, end), codeBackground, linkColor)
                val startIdx = length
                append(inner)
                addStyle(SpanStyle(fontWeight = FontWeight.Bold), startIdx, length)
                i = end + 2
                continue
            }
        }

        // Strikethrough ~~...~~
        if (text.startsWith("~~", i)) {
            val end = text.indexOf("~~", i + 2)
            if (end > i + 2) {
                val inner = parseInlineMarkdown(text.substring(i + 2, end), codeBackground, linkColor)
                val startIdx = length
                append(inner)
                addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), startIdx, length)
                i = end + 2
                continue
            }
        }

        // Link [label](url)
        if (text[i] == '[') {
            val closeBracket = text.indexOf(']', i + 1)
            if (closeBracket > i + 1 && closeBracket + 1 < len && text[closeBracket + 1] == '(') {
                val closeParen = text.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    val label = text.substring(i + 1, closeBracket)
                    val url = text.substring(closeBracket + 2, closeParen).trim()
                    val isSafeHttp = url.startsWith("https://", ignoreCase = true) ||
                        url.startsWith("http://", ignoreCase = true)
                    val startIdx = length
                    append(label)
                    if (isSafeHttp) {
                        addLink(
                            LinkAnnotation.Url(
                                url = url,
                                styles = TextLinkStyles(
                                    style = SpanStyle(
                                        color = linkColor,
                                        textDecoration = TextDecoration.Underline
                                    )
                                )
                            ),
                            startIdx,
                            length
                        )
                    } else {
                        addStyle(
                            SpanStyle(textDecoration = TextDecoration.Underline),
                            startIdx,
                            length
                        )
                    }
                    i = closeParen + 1
                    continue
                }
            }
        }

        // Italic *...* (on same line, non-empty, avoid matching literal multiplication like "2 * 3")
        if (text[i] == '*' && i + 1 < len && !text[i + 1].isWhitespace()) {
            val lineEnd = text.indexOf('\n', i + 1).let { if (it == -1) len else it }
            val end = text.indexOf('*', i + 1)
            if (end in (i + 1) until lineEnd && !text[end - 1].isWhitespace()) {
                val inner = parseInlineMarkdown(text.substring(i + 1, end), codeBackground, linkColor)
                val startIdx = length
                append(inner)
                addStyle(SpanStyle(fontStyle = FontStyle.Italic), startIdx, length)
                i = end + 1
                continue
            }
        }

        // Italic _..._ only on non-alphanumeric word boundaries so identifiers like month_summary stay intact
        if (text[i] == '_' && i + 1 < len && !text[i + 1].isWhitespace() &&
            (i == 0 || !text[i - 1].isLetterOrDigit())
        ) {
            val lineEnd = text.indexOf('\n', i + 1).let { if (it == -1) len else it }
            val end = text.indexOf('_', i + 1)
            if (end in (i + 1) until lineEnd && !text[end - 1].isWhitespace() &&
                (end + 1 == len || !text[end + 1].isLetterOrDigit())
            ) {
                val inner = parseInlineMarkdown(text.substring(i + 1, end), codeBackground, linkColor)
                val startIdx = length
                append(inner)
                addStyle(SpanStyle(fontStyle = FontStyle.Italic), startIdx, length)
                i = end + 1
                continue
            }
        }

        append(text[i])
        i++
    }
}

@Composable
internal fun ChatFormattedMessage(
    text: String,
    textColor: Color,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    modifier: Modifier = Modifier
) {
    val normalized = remember(text) { normalizeChatMarkup(text) }
    val blocks = remember(normalized) { parseMarkdownBlocks(normalized) }
    val codeBackground = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)
    val inlineCodeBackground = textColor.copy(alpha = 0.1f)
    val linkColor = MaterialTheme.colorScheme.primary

    if (blocks.isEmpty()) {
        Text(
            text = normalized,
            style = style,
            color = textColor,
            modifier = modifier
        )
        return
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        blocks.forEach { block ->
            when (block) {
                is ChatMarkdownBlock.Heading -> {
                    val annotated = remember(block.text, inlineCodeBackground, linkColor) {
                        parseInlineMarkdown(block.text, inlineCodeBackground, linkColor)
                    }
                    val fontSize = when (block.level) {
                        1 -> 18.sp
                        2 -> 16.sp
                        else -> style.fontSize
                    }
                    Text(
                        text = annotated,
                        style = style.copy(fontSize = fontSize, fontWeight = FontWeight.Bold),
                        color = textColor
                    )
                }

                is ChatMarkdownBlock.ListItem -> {
                    val annotated = remember(block.text, inlineCodeBackground, linkColor) {
                        parseInlineMarkdown(block.text, inlineCodeBackground, linkColor)
                    }
                    Row(
                        modifier = Modifier.padding(start = (block.indentLevel * 12).dp),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        Text(
                            text = block.marker,
                            style = style,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor
                        )
                        Text(
                            text = annotated,
                            style = style,
                            color = textColor,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }

                is ChatMarkdownBlock.CodeBlock -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(codeBackground, RoundedCornerShape(8.dp))
                            .padding(Spacing.sm)
                    ) {
                        Text(
                            text = block.code,
                            style = style.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                            color = textColor
                        )
                    }
                }

                is ChatMarkdownBlock.Paragraph -> {
                    val annotated = remember(block.text, inlineCodeBackground, linkColor) {
                        parseInlineMarkdown(block.text, inlineCodeBackground, linkColor)
                    }
                    Text(
                        text = annotated,
                        style = style,
                        color = textColor
                    )
                }
            }
        }
    }
}

private val THINK_CLOSED_REGEX = Regex("<think\\b[^>]*>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE)
private val THINK_OPEN_REGEX = Regex("<think\\b[^>]*>[\\s\\S]*$", RegexOption.IGNORE_CASE)
private val PRE_REGEX = Regex("<pre\\b[^>]*>([\\s\\S]*?)</pre>", RegexOption.IGNORE_CASE)
private val BR_REGEX = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
private val P_OPEN_REGEX = Regex("<(?:p|div)\\b[^>]*>", RegexOption.IGNORE_CASE)
private val P_CLOSE_REGEX = Regex("</(?:p|div)>", RegexOption.IGNORE_CASE)
private val STRONG_REGEX = Regex("<(?:b|strong)\\b[^>]*>([\\s\\S]*?)</(?:b|strong)>", RegexOption.IGNORE_CASE)
private val EM_REGEX = Regex("<(?:i|em)\\b[^>]*>([\\s\\S]*?)</(?:i|em)>", RegexOption.IGNORE_CASE)
private val CODE_TAG_REGEX = Regex("<code\\b[^>]*>([\\s\\S]*?)</code>", RegexOption.IGNORE_CASE)
private val HEADING_TAG_REGEX = Regex("<h([1-6])\\b[^>]*>([\\s\\S]*?)</h\\1>", RegexOption.IGNORE_CASE)
private val LI_REGEX = Regex("<li\\b[^>]*>([\\s\\S]*?)</li>", RegexOption.IGNORE_CASE)
private val LIST_CONTAINER_REGEX = Regex("</?(?:ul|ol)\\b[^>]*>", RegexOption.IGNORE_CASE)
private val GENERIC_HTML_TAG_REGEX = Regex("</?[a-zA-Z][a-zA-Z0-9:-]*(?:\\s+[^>]*)?>")
private val EXCESS_NEWLINES_REGEX = Regex("\n{3,}")

private val MD_HEADING_REGEX = Regex("^(#{1,6})\\s+(.+)$")
private val MD_UNORDERED_REGEX = Regex("^(\\s*)[-*+•]\\s+(.+)$")
private val MD_ORDERED_REGEX = Regex("^(\\s*)(\\d+)\\.\\s+(.+)$")
