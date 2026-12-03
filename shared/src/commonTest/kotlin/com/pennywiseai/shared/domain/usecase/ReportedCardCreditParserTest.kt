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

    @Test
    fun bangladeshCardAvailabilityIsObservedWithoutConvertingAnAccountDeposit() {
        val purchase = "BDT 1,234.50 transaction was made on card ending 1234 at TEST SHOP on 18-Sep-26. " +
            "Available credit: BDT 50,000.00. Enquiries:12345"
        val parsed = parse(purchase, "StanChartBD")
        assertEquals("CREDIT", parsed.type)
        assertEquals("1234.50", parsed.amount)
        assertNull(parsed.balance)
        val reported = assertNotNull(parsed.reportedCredit(100))
        assertEquals("BDT", reported.currency)
        assertEquals(5_000_000L, reported.availableMinor)
        val deposit = "Dear Client, BDT 100.00 was deposited to Acc. ending xxxxxxx5678 on 02-Nov-26. " +
            "Available balance is now BDT 200.00. For enquiries, please call 12345."
        val depositRow = parse(deposit, "StanChartBD")
        assertEquals("200.00", depositRow.balance)
        assertNull(depositRow.reportedCredit(100))
    }

    @Test
    fun arabicEgyptianCreditAvailabilityRequiresACreditCardAndExplicitEgyptianPounds() {
        val message = "تم خصم 100.50 جم من بطاقة الائتمان رقم 1111 عند TEST SHOP " +
            "يوم 09-10 الساعة 10:11 المتاح 9000.00 جم"
        val purchase = parse(message, "BanK-AlAhly")
        assertEquals("EXPENSE", purchase.type)
        assertNull(purchase.balance)
        val reported = assertNotNull(purchase.reportedCredit(100))
        assertEquals("EGP", reported.currency)
        assertEquals(900_000L, reported.availableMinor)
        val debit = parse(message.replace("الائتمان", "الخصم المباشر"), "BanK-AlAhly")
        assertEquals("9000.00", debit.balance)
        assertNull(debit.reportedCredit(100))
        assertNull(parse(message.replace("9000.00 جم", "9000.00 USD"), "BanK-AlAhly").reportedCredit(100))
    }

    @Test
    fun englishCrossCurrencyPurchasesKeepSeparateAvailableCreditCurrencies() {
        val samples = listOf(
            Triple("CIB", "EGP", "Your credit card ending with#1234 was charged for USD 20.00 at TEST SHOP " +
                "on 01/01/30 at 10:00. Card available limit is EGP 1,500.05."),
            Triple("JM-ICICIT-S", "INR", "USD 20.00 spent using ICICI Bank Card XX1234 on 01-Jan-30 on TEST SHOP. " +
                "Avl Limit: INR 1,500.05."),
            Triple("AX-AXISBK-S", "INR", "Spent USD 20.00 Axis Bank Card no. XX1234 01-01-30 10:00:00 IST " +
                "TEST SHOP Avl Limit: INR 1,500.05")
        )
        for ((sender, availabilityCurrency, message) in samples) {
            val parsed = parse(message, sender)
            assertEquals("USD", parsed.currency)
            assertEquals("20.00", parsed.amount)
            assertNull(parsed.balance)
            val reported = assertNotNull(parsed.reportedCredit(100), sender)
            assertEquals(availabilityCurrency, reported.currency)
            assertEquals(150_005L, reported.availableMinor)
            assertEquals("1234", reported.cardLast4)
        }
    }

    @Test
    fun emiratesIslamicKeepsCardAvailabilityOutOfTheBalanceEvenWhenTheFieldIsInvalid() {
        val message = """
            Credit Card Purchase
            Card Ending: 1234
            At: TEST SHOP
            Amount: EUR 20.00
            Date: 21/12/2024, 20:12
            Available Limit: AED 5,000.00
        """.trimIndent()
        val parsed = parse(message, "EI SMS")
        assertEquals("EUR", parsed.currency)
        assertEquals("20.00", parsed.amount)
        assertNull(parsed.balance)
        val available = assertNotNull(parsed.reportedCredit(100))
        assertEquals("AED", available.currency)
        assertEquals(500_000L, available.availableMinor)
        val invalid = parse(message.replace("5,000.00", "5,00.00"), "EI SMS")
        assertNull(invalid.balance)
        assertNull(invalid.reportedCredit(100))
        val depositBalance = parse(
            message.replace("Credit Card Purchase", "Debit Card Purchase").replace("Available Limit", "Available Balance"),
            "EI SMS"
        )
        assertEquals("5000.00", depositBalance.balance)
        assertNull(depositBalance.reportedCredit(100))
    }

    @Test
    fun standardCharteredPakistanKeepsAvailableLimitOutOfTheAccountBalance() {
        val purchase = "Dear Client, PKR 19.98 have been paid at TEST SHOP on 23-03-26 using Credit Card no 1234. " +
            "Avail Limit PKR5174.79. SCBPL"
        val parsed = parse(purchase, "9220")
        assertEquals("19.98", parsed.amount)
        assertEquals("CREDIT", parsed.type)
        assertNull(parsed.balance)
        val available = assertNotNull(parsed.reportedCredit(100))
        assertEquals("PKR", available.currency)
        assertEquals(517_479L, available.availableMinor)
        val debit = parse(purchase.replace("Credit Card", "Debit Card"), "9220")
        assertNull(debit.balance)
        assertNull(debit.reportedCredit(100))
    }

    @Test
    fun emiratesNbdTakesTheReportedCurrencyFromItsCreditField() {
        val purchase = "Purchase of USD 100.00 with Credit Card ending 1234 at TEST SHOP. Avl Cr. Limit is AED 10,000.00"
        val parsed = parse(purchase, "ENBD")
        assertEquals("USD", parsed.currency)
        assertEquals("100.00", parsed.amount)
        assertNull(parsed.balance)
        val available = assertNotNull(parsed.reportedCredit(100))
        assertEquals("AED", available.currency)
        assertEquals(1_000_000L, available.availableMinor)
        assertNull(parse(purchase + ". Avl Cr. Limit is USD 10,000.00", "ENBD").reportedCredit(100))
    }

    private fun parse(message: String, sender: String = "DubaiFirst") =
        assertIs<BankParseAttempt.Parsed>(parseBankSms(sender, message, 100)).sms
}

internal fun dubaiFirstMessage(usd: String, availableAed: String) =
    "Card Transaction\nCard ending with: 1111\nAmount: USD $usd\nAt: TEST STORE\nAvailable Balance: AED $availableAed"
