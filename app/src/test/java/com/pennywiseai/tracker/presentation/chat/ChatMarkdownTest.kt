package com.pennywiseai.tracker.presentation.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMarkdownTest {

    @Test
    fun `normalizeChatMarkup converts HTML formatting and strips think and unknown tags`() {
        val raw = "<think>internal reasoning</think><p>Total spent is <b>$475.48</b> &amp; <i>19</i> items.<br/>Next line < 500.</p><custom-tag>ok</custom-tag>"
        val normalized = normalizeChatMarkup(raw)

        assertFalse(normalized.contains("internal reasoning"))
        assertFalse(normalized.contains("<custom-tag>"))
        assertTrue(normalized.contains("**\$475.48** & *19* items."))
        assertTrue(normalized.contains("Next line < 500."))
        assertTrue(normalized.contains("ok"))
    }

    @Test
    fun `parseMarkdownBlocks separates headings lists code blocks and paragraphs`() {
        val md = """
            ## Monthly Breakdown
            - **Food**: $120.00
            1. Invested $600

            ```
            total = 475.48
            ```
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertEquals(4, blocks.size)
        assertTrue(blocks[0] is ChatMarkdownBlock.Heading)
        assertEquals(2, (blocks[0] as ChatMarkdownBlock.Heading).level)
        assertTrue(blocks[1] is ChatMarkdownBlock.ListItem)
        assertEquals("•", (blocks[1] as ChatMarkdownBlock.ListItem).marker)
        assertTrue(blocks[2] is ChatMarkdownBlock.ListItem)
        assertEquals("1.", (blocks[2] as ChatMarkdownBlock.ListItem).marker)
        assertTrue(blocks[3] is ChatMarkdownBlock.CodeBlock)
    }

    @Test
    fun `parseInlineMarkdown applies bold italic strike code and keeps snake_case intact`() {
        val annotated = parseInlineMarkdown(
            text = "Call **month_summary** with `count` or *italic* and ~~old~~.",
            codeBackground = Color.Gray,
            linkColor = Color.Blue
        )

        assertEquals("Call month_summary with count or italic and old.", annotated.text)
        assertTrue(annotated.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(annotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
        assertTrue(annotated.spanStyles.any { it.item.textDecoration == TextDecoration.LineThrough })
        // Underscore inside bolded identifier month_summary must NOT become italic
        val italicSpans = annotated.spanStyles.filter { it.item.fontStyle == FontStyle.Italic }
        assertEquals(1, italicSpans.size)
        assertEquals("italic", annotated.text.substring(italicSpans.first().start, italicSpans.first().end))
    }
}
