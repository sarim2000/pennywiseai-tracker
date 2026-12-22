package com.pennywiseai.tracker.presentation.chat

import com.pennywiseai.tracker.data.database.entity.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatReplyAnnounceTest {
    private val welcome = ChatMessage(message = "welcome", isUser = false)
    private val asked = ChatMessage(message = "question", isUser = true)
    private val answer = ChatMessage(message = "answer", isUser = false)
    private val added = ChatMessage(message = "Added", isUser = false)

    @Test
    fun `a reply to the user's question is read out`() {
        assertEquals(answer, replyToAnnounce(listOf(asked, answer), lastSeenId = asked.id))
    }

    @Test
    fun `history, the question itself, a welcome and a card's line are not`() {
        assertNull(replyToAnnounce(listOf(asked, answer), lastSeenId = null))
        assertNull(replyToAnnounce(listOf(asked), lastSeenId = welcome.id))
        assertNull(replyToAnnounce(listOf(welcome), lastSeenId = answer.id))
        assertNull(replyToAnnounce(listOf(asked, answer, added), lastSeenId = answer.id))
        assertNull(replyToAnnounce(listOf(asked, answer), lastSeenId = answer.id))
    }
}
