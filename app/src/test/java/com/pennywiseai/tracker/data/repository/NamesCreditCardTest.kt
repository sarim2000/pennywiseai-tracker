package com.pennywiseai.tracker.data.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A refund or reversal can be the first message seen for a card, so its words decide the card's kind. */
class NamesCreditCardTest {
    @Test
    fun `reads the number before the phrase and after a card number label`() {
        assertTrue(namesCreditCard("Reverse Transaction By: *4321;\nCredit Card Amount: SAR 25.00", "4321"))
        assertTrue(namesCreditCard("Card type: Visa Lifestyle Credit Card \nCard Number: 400000_4321 \n", "4321"))
        assertTrue(namesCreditCard("refund on your credit card#4321", "4321"))
    }

    @Test
    fun `a shop's name does not make a debit card a credit card`() {
        assertFalse(namesCreditCard("CREDIT CARD SERVICES on your debit card#4321", "4321"))
        assertFalse(namesCreditCard("At: CREDIT CARD SERVICES\nCard Number: 400000_4321", "4321"))
        assertFalse(namesCreditCard("At: PAY MY CREDIT CARD\nCard Number: 400000_4321", "4321"))
        assertFalse(namesCreditCard("By: *4321;\nDebit Card Amount: SAR 25.00", "4321"))
    }
}
