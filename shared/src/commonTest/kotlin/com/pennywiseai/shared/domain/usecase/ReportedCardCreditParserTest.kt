package com.pennywiseai.shared.domain.usecase

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ReportedCardCreditParserTest {
    @Test
    fun authorisedDubaiFirstCardPurchaseCarriesAvailableAedCreditWithoutAnOutstandingBalance() {
        val parsed = parse(dubaiFirstMessage("20.00", "10247.04"))
        assertEquals("USD", parsed.currency)
        assertEquals("AED", parsed.accountCurrency)
        assertNull(parsed.balance)
        val credit = assertNotNull(parsed.reportedCredit(100))
        assertEquals("AED", credit.currency)
        assertEquals(1_024_704L, credit.availableMinor)
        assertEquals(100L, credit.reportedAtEpochMillis)
        assertEquals("1111", credit.cardLast4)
    }

    @Test
    fun missingAvailableCreditRefundsAndOtherCurrenciesDoNotBecomeObservations() {
        val message = dubaiFirstMessage("20.00", "1000.00")
        assertNull(parse(message.substringBefore("\nAvailable")).reportedCredit(100))
        assertNull(parse(message.replace("Card Transaction", "Card Refund")).reportedCredit(100))
        assertNull(parse(message.replace("Balance: AED", "Balance: JOD")).reportedCredit(100))
        assertNull(parse(message).reportedCredit(0))
    }

    private fun parse(message: String) =
        assertIs<BankParseAttempt.Parsed>(parseBankSms("DubaiFirst", message, 100)).sms
}

internal fun dubaiFirstMessage(usd: String, availableAed: String) =
    "Card Transaction\nCard ending with: 1111\nAmount: USD $usd\nAt: TEST STORE\nAvailable Balance: AED $availableAed"
