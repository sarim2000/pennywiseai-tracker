package com.pennywiseai.tracker.presentation.add

import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class SharedTextTransactionTest {
    private val debitEmail = """
        Hi Name,
        ₹18 debited from your slice account xx1234 via UPI.
        Transaction date    02-Dec-26
        To    Merchant
        RRN    6178993120223
        Best,
        Team slice
        Digital safety tips
    """.trimIndent()

    @Test
    fun `debit email is read in full`() {
        val d = SharedTextTransaction.read(debitEmail)!!
        assertEquals(BigDecimal("18"), d.amount)
        assertEquals("INR", d.currency)
        assertEquals(TransactionType.EXPENSE, d.type)
        assertEquals("Merchant", d.merchant)
        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 0), d.dateTime)
        assertEquals("1234", d.last4)
        assertEquals("6178993120223", d.reference)
    }

    @Test
    fun `a credit card spend is read in full, whichever spaces line its columns up`() {
        listOf("    ", "\t", "\u00A0\u00A0\u00A0\u00A0", " \u00A0 ", "\n").forEach { gap ->
            val d = SharedTextTransaction.read(
                "₹10 spent on your slice credit card xx1234 via UPI.\nTransaction date${gap}29-Dec-26\nTo${gap}Test Person\nRRN${gap}100000000001"
            )!!
            assertEquals(TransactionType.CREDIT, d.type)
            assertEquals(BigDecimal("10"), d.amount)
            assertEquals("Test Person", d.merchant)
            assertEquals("1234", d.last4)
            assertEquals(LocalDateTime.of(2026, 12, 29, 0, 0), d.dateTime)
            assertEquals("100000000001", d.reference)
        }
    }

    @Test
    fun `a card spend with paise is one, money back for it isn't`() {
        fun type(text: String) = SharedTextTransaction.read(text)!!.type
        assertEquals(TransactionType.CREDIT, type("You spent ₹10.50 on your Test credit card xx1234."))
        assertEquals(TransactionType.INCOME, type("₹25 cashback credited to your account for a purchase on your credit card xx1234."))
        assertEquals(TransactionType.INCOME, type("INR 500 refunded for a purchase on your Test credit card xx1234."))
    }

    @Test
    fun `a reference is read however it's joined to its label`() {
        fun reference(tail: String) = SharedTextTransaction.read("Rs.450.00 debited from A/c XX1234 to Cafe Test. $tail")!!.reference
        assertEquals("000000000001", reference("RRN-000000000001"))
        assertEquals("TEST000000000001", reference("UTR: TEST000000000001"))
        assertEquals("100000000001", reference("(UPI Ref No. 100000000001)"))
        assertEquals("100000000001", reference("Order reference: 12345678. RRN: 100000000001"))
        assertNull(reference("Order reference: ORD12345678"))
        assertNull(reference("Order\treference: ORD12345678"))
        assertEquals("TXN123456", reference("Reference: TXN123456"))
        assertNull(reference("Ref your statement 12345678"))
    }

    @Test
    fun `paying a credit card's bill isn't card spending`() {
        assertEquals(TransactionType.EXPENSE, SharedTextTransaction.read("₹500 paid towards your Test credit card xx1234.")!!.type)
    }

    @Test
    fun `credit email is income from the sender`() {
        val d = SharedTextTransaction.read(
            "Hello,\n₹2,500 credited to your account xx4321 via UPI.\nDate    03-Dec-2026 14:05\nFrom  Sender Name\nRegards"
        )!!
        assertEquals(BigDecimal("2500"), d.amount)
        assertEquals(TransactionType.INCOME, d.type)
        assertEquals("Sender Name", d.merchant)
        assertEquals("4321", d.last4)
        assertEquals(LocalDateTime.of(2026, 12, 3, 14, 5), d.dateTime)
    }

    @Test
    fun `other currency is reported as is`() {
        val d = SharedTextTransaction.read("You paid $12.50 to Streaming Co on card xx9876.")!!
        assertEquals("USD", d.currency)
        assertEquals(BigDecimal("12.50"), d.amount)
    }

    @Test
    fun `sms shaped debit still reads`() {
        val d = SharedTextTransaction.read("Rs.450.00 debited from A/c XX1234 on 02-12-26 to Cafe Test. Avl Bal Rs.9,000.00")!!
        assertEquals(BigDecimal("450.00"), d.amount)
        assertEquals(TransactionType.EXPENSE, d.type)
        assertNotNull(d.merchant)
        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 0), d.dateTime)
    }

    @Test
    fun `an afternoon time and a spaced short year are read`() {
        val pm = SharedTextTransaction.read("₹40 debited from your account xx1234.\nDate: 03-Nov-2026 02:05 PM\nTo  Test Shop")!!
        assertEquals(LocalDateTime.of(2026, 11, 3, 14, 5), pm.dateTime)
        val spaced = SharedTextTransaction.read("Rs.450.00 debited from A/c XX1234 on 02 Nov 26 at 12:10 am to Cafe Test.")!!
        assertEquals(LocalDateTime.of(2026, 11, 2, 0, 10), spaced.dateTime)
    }

    @Test
    fun `a value on the line under its label is read`() {
        val d = SharedTextTransaction.read(
            "Hi Name,\n₹18 debited from your account xx1234 via UPI.\nTransaction date\n02-NOV-26\nTo\nTest Merchant\nRRN\n100000000001"
        )!!
        assertEquals("Test Merchant", d.merchant)
        assertEquals(LocalDateTime.of(2026, 11, 2, 0, 0), d.dateTime)
    }

    @Test
    fun `otp and plain notes read nothing`() {
        assertNull(SharedTextTransaction.read("123456 is your OTP. Do not share it with anyone. Never share OTP."))
        assertNull(SharedTextTransaction.read("Meet at 5 with 2 friends, budget 450"))
        assertNull(SharedTextTransaction.read("Your balance is ₹5,000 as of today"))
    }
}
