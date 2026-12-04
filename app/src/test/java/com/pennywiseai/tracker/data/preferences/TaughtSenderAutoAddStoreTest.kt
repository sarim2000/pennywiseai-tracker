package com.pennywiseai.tracker.data.preferences

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaughtSenderAutoAddStoreTest {
    private var saved: String? = null
    private val store: TaughtSenderAutoAddStore

    init {
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putString(any(), any()) } answers { saved = secondArg(); editor }
        val prefs = mockk<SharedPreferences>()
        every { prefs.getString(any(), any()) } answers { saved }
        every { prefs.edit() } returns editor
        val context = mockk<Context>()
        every { context.applicationContext } returns context
        every { context.getSharedPreferences(any(), any()) } returns prefs
        store = TaughtSenderAutoAddStore(context)
    }

    private val sender = "ZQTBNK"

    @Test
    fun `the third confirmation earns the offer, and not before`() {
        repeat(2) { store.recordConfirmation(sender) }
        assertFalse(store.state(sender).offerPending)
        store.recordConfirmation(sender)
        assertTrue(store.state(sender).offerPending)
    }

    @Test
    fun `Not now ends the offer for good`() {
        repeat(3) { store.recordConfirmation(sender) }
        store.dismissOffer(sender)
        assertFalse(store.state(sender).offerPending)
        store.recordConfirmation(sender)
        assertFalse(store.state(sender).offerPending)
        assertNull("still off", store.onSince(sender))
    }

    @Test
    fun `turning on answers the offer, and turning off does not bring it back`() {
        repeat(3) { store.recordConfirmation(sender) }
        store.turnOn(sender, now = 5_000L)
        assertEquals(5_000L, store.onSince(sender))
        assertFalse(store.state(sender).offerPending)
        store.turnOff(sender)
        assertNull(store.onSince(sender))
        assertFalse(store.state(sender).offerPending)
    }

    @Test
    fun `a key is used as given, and each key has its own count`() {
        store.recordConfirmation("ABCDEF")
        store.recordConfirmation("ABCDEF")
        assertEquals(2, store.state("ABCDEF").confirmed)
        assertEquals(0, store.state("OTHER").confirmed)
        assertEquals(LearnedSendersStore.normalize("XX-ABCDEF"), "ABCDEF")
    }

    @Test
    fun `a sender nobody switched on is off`() {
        assertNull(store.onSince("NEVERSEEN"))
    }
}
