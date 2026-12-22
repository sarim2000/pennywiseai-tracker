package com.pennywiseai.tracker.aiaccess

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RelayUrlTest {
    @Test
    fun `accepts https relays and strips the connector path`() {
        assertEquals("https://relay.example.com", AiRelayClient.normalizeRelayUrl(" https://relay.example.com/mcp/ "))
        assertEquals("https://example.com/pw", AiRelayClient.normalizeRelayUrl("https://example.com/pw/"))
    }

    @Test
    fun `accepts http and https self-hosted relays and rejects malformed URLs`() {
        assertEquals("http://relay.example.com", AiRelayClient.normalizeRelayUrl("http://relay.example.com"))
        assertNull(AiRelayClient.normalizeRelayUrl("relay.example.com"))
        assertNull(AiRelayClient.normalizeRelayUrl("https://"))
    }
}
