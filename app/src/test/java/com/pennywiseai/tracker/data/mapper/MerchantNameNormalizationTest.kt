package com.pennywiseai.tracker.data.mapper

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

class MerchantNameNormalizationTest {
    private fun merchantOf(name: String) = ParsedTransaction(
        amount = BigDecimal.ONE, type = TransactionType.EXPENSE, merchant = name, reference = null,
        accountLast4 = "0000", balance = null, smsBody = "Synthetic transaction", sender = "TEST",
        timestamp = 0, bankName = "Example Bank"
    ).toEntity().merchantName

    @Test fun addedAtmPrefixStaysUppercase() {
        assertEquals("ATM - Sample Branch", merchantOf("ATM - SAMPLE BRANCH"))
        assertEquals("ATM - Sample Branch", merchantOf("ATM - Sample Branch"))
    }

    @Test fun atmFromTheSmsIsNormalizedLikeAnyOtherWord() {
        assertEquals("Atm Sample Mall", merchantOf("ATM SAMPLE MALL"))
        assertEquals("Cib (atm)", merchantOf("CIB (ATM)"))
    }

    @Test fun otherAllCapsWordsAreTitleCased() {
        assertEquals("Sample Market", merchantOf("SAMPLE MARKET"))
        assertEquals("Atmosphere Cafe", merchantOf("ATMOSPHERE CAFE"))
    }

    @Test fun mixedCaseNameIsKept() {
        assertEquals("ATM Withdrawal", merchantOf("ATM Withdrawal"))
    }
}
