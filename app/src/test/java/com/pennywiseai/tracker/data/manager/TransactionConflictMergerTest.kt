package com.pennywiseai.tracker.data.manager

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class TransactionConflictMergerTest {

    @Test
    fun `merges SMS first and records conflicting Email fields in description`() {
        val sms = TransactionEntity(
            id = 42L,
            amount = BigDecimal("173.00"),
            merchantName = "Amazon Pay",
            category = "Shopping",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 12, 1, 14, 20, 0),
            accountNumber = "7890",
            reference = null,
            balanceAfter = BigDecimal("15420.50"),
            bankName = "HDFC Bank",
            smsSender = "VM-HDFCBK-S",
            smsBody = "Rs.173 debited from A/c **7890 at Amazon Pay",
            transactionHash = "sms-hash"
        )
        val email = TransactionEntity(
            id = 0L,
            amount = BigDecimal("173.00"),
            merchantName = "AMAZON GIFT CARD",
            category = "Shopping",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 12, 1, 14, 25, 0),
            accountNumber = "0987",
            reference = "991122334455",
            balanceAfter = null,
            bankName = "HDFC Bank",
            smsSender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in"),
            smsBody = "Thank you for using Debit Card ending 0987...",
            transactionHash = "email-hash"
        )

        val merged = TransactionConflictMerger.mergeSmsAndEmail(
            existing = sms,
            incoming = email,
            existingIsSms = true
        )

        assertEquals(42L, merged.id)
        assertEquals("Amazon Pay", merged.merchantName)
        assertEquals("7890", merged.accountNumber)
        assertEquals("991122334455", merged.reference)
        assertEquals(BigDecimal("15420.50"), merged.balanceAfter)
        assertEquals("VM-HDFCBK-S", merged.smsSender)
        val desc = merged.description.orEmpty()
        assertTrue(desc.contains("Merchant: AMAZON GIFT CARD"))
        assertTrue(desc.contains("A/c or Card: **0987"))
        assertTrue(desc.contains("Email time:"))
    }

    @Test
    fun `when Email arrived first and SMS arrives second, SMS fields still take precedence and row id is kept`() {
        val emailExisting = TransactionEntity(
            id = 99L,
            amount = BigDecimal("3000.00"),
            merchantName = "DAS SAD LTD/NFB123",
            category = "Bills & Utilities",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 11, 16, 12, 0, 0),
            accountNumber = "7890",
            reference = "ABCXYZ2488511214417725",
            balanceAfter = null,
            bankName = "HDFC Bank",
            smsSender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in"),
            smsBody = "UMRN email body",
            lentSharesTotal = BigDecimal("1500.00"),
            transactionHash = "email-hash"
        )
        val smsIncoming = TransactionEntity(
            id = 0L,
            amount = BigDecimal("3000.00"),
            merchantName = "DAS SAD Utility",
            category = "Miscellaneous",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 11, 16, 9, 15, 0),
            accountNumber = "7890",
            reference = "600112233445",
            balanceAfter = BigDecimal("22000.00"),
            bankName = "HDFC Bank",
            smsSender = "VM-HDFCBK-S",
            smsBody = "Auto debit SMS body",
            transactionHash = "sms-hash"
        )

        val merged = TransactionConflictMerger.mergeSmsAndEmail(
            existing = emailExisting,
            incoming = smsIncoming,
            existingIsSms = false
        )

        assertEquals(99L, merged.id)
        assertEquals("DAS SAD Utility", merged.merchantName)
        assertEquals("600112233445", merged.reference)
        assertEquals(BigDecimal("22000.00"), merged.balanceAfter)
        assertEquals("VM-HDFCBK-S", merged.smsSender)
        assertEquals("Bills & Utilities", merged.category)
        assertEquals(BigDecimal("1500.00"), merged.lentSharesTotal)
        val desc = merged.description.orEmpty()
        assertTrue(desc.contains("Merchant: DAS SAD LTD/NFB123"))
        assertTrue(desc.contains("Ref: ABCXYZ2488511214417725"))
    }
}
