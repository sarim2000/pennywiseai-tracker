package com.pennywiseai.shared.domain.cards

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CardCreditEvidenceTest {
    @Test
    fun legacyCreditEvidenceKeepsOriginalPurchaseCurrencySeparate() {
        val evidence = assertNotNull(parseCardCreditEvidence(
            "Emirates Islamic", "1234", 22, "EI SMS", LEGACY_EMIRATES_CARD_PURCHASE, 100
        ))
        assertEquals(22L, evidence.expectedTransactionId)
        assertEquals(2_000L, evidence.transactionAmountMinor)
        assertEquals("EUR", evidence.transactionCurrency)
        assertEquals(500_000L, evidence.legacyAvailabilityMinor)
        assertEquals(500_000L, evidence.credit.availableMinor)
        assertEquals("AED", evidence.credit.currency)
    }

    @Test
    fun pakistaniCardCanSupplyLegacyEvidenceButOtherVerifiedCardsOnlyRecaptureCredit() {
        val pakistan = "Dear Client, PKR 19.98 have been paid at TEST SHOP on 23-03-26 using Credit Card no 1234. " +
            "Avail Limit PKR5174.79. SCBPL"
        val evidence = assertNotNull(parseCardCreditEvidence("Standard Chartered Bank", "1234", null, "9220", pakistan, 100))
        assertEquals("PKR", evidence.credit.currency)
        assertEquals(517_479L, evidence.legacyAvailabilityMinor)
        val dubai = "Card Transaction\nCard ending with: 1111\nAmount: AED 20.00\nAt: TEST SHOP\nAvailable Balance: AED 80.00"
        val availability = assertNotNull(parseCardCreditEvidence("Dubai First", "1111", null, null, dubai, 100))
        assertEquals(8_000L, availability.credit.availableMinor)
        assertNull(availability.legacyAvailabilityMinor)
    }

    @Test
    fun fabAndNationsTrustCardsSupplyLegacyEvidence() {
        // Both stored "Available Balance" as the amount owed before #1739. The sender is optional in the sheet.
        val fab = "Credit Card Purchase\nDebit\nAccount XXXX0002\nCard XXXX1234\nUSD 20.00\n" +
            "TEST SHOP NEW YORK USA\n23/09/25 16:17\nAvailable Balance AED 4530.16"
        val fabEvidence = assertNotNull(parseCardCreditEvidence("First Abu Dhabi Bank", "0002", null, null, fab, 100))
        assertEquals("USD", fabEvidence.transactionCurrency)
        assertEquals(453_016L, fabEvidence.legacyAvailabilityMinor)
        val nations = "Transaction Approved on your Card 123456******1234 for LKR 500.00 at TEST SHOP " +
            "Available Bal LKR 12345.73  Call 0114315315 for any inquiry."
        val nationsEvidence = assertNotNull(
            parseCardCreditEvidence("Nations Trust Bank", "1234", null, null, nations, 100)
        )
        assertEquals(1_234_573L, nationsEvidence.legacyAvailabilityMinor)
    }

    @Test
    fun refusesWrongCardsAmbiguousMessagesAndOrdinaryDebitCardBalances() {
        assertNull(parseCardCreditEvidence("Emirates Islamic", "9999", null, null, LEGACY_EMIRATES_CARD_PURCHASE, 100))
        assertNull(parseCardCreditEvidence(
            "Emirates Islamic", "1234", null, null, "$LEGACY_EMIRATES_CARD_PURCHASE\nAvailable Limit: AED 12.00", 100
        ))
        val debit = LEGACY_EMIRATES_CARD_PURCHASE.replace("Credit Card Purchase", "Debit Card Purchase")
            .replace("Available Limit", "Available Balance")
        assertNull(parseCardCreditEvidence("Emirates Islamic", "1234", null, null, debit, 100))
    }
}

internal val LEGACY_EMIRATES_CARD_PURCHASE = """
    Credit Card Purchase
    Card Ending: 1234
    At: TEST SHOP
    Amount: EUR 20.00
    Date: 21/12/2024, 20:12
    Available Limit: AED 5,000.00
""".trimIndent()
