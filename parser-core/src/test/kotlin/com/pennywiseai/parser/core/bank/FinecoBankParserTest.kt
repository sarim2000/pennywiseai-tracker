package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

/** Synthetic card digits, shops and phone number; the wording is the bank's (#1832). */
class FinecoBankParserTest {

    private fun sms(amount: String, shop: String, card: String = "***1234") =
        "Fineco - SMS Gratuito: Autorizzato utilizzo Carta $card Importo: $amount, per: $shop Info: 0200000000"

    private fun paid(amount: String, merchant: String, currency: String = "EUR", card: String? = "1234") = ExpectedTransaction(
        amount = BigDecimal(amount), currency = currency, type = TransactionType.EXPENSE,
        merchant = merchant, accountLast4 = card, isFromCard = true
    )

    private fun case(name: String, message: String, expected: ExpectedTransaction) =
        ParserTestCase(name = name, message = message, sender = "Fineco", expected = expected)

    private fun ignored(name: String, message: String) =
        ParserTestCase(name = name, message = message, sender = "Fineco", shouldParse = false)

    @TestFactory
    fun `fineco parser reads card payments`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
        parser = FinecoBankParser(),
        testCases = listOf(
            ParserTestCase(
                name = "Card payment",
                message = "Fineco - SMS Gratuito: Autorizzato utilizzo Carta ***1234 Importo: 6,01 EUR, per: SumUp Bar Centrale Info: 0200000000",
                sender = "Fineco",
                expected = ExpectedTransaction(
                    amount = BigDecimal("6.01"),
                    currency = "EUR",
                    type = TransactionType.EXPENSE,
                    merchant = "SumUp Bar Centrale",
                    accountLast4 = "1234",
                    isFromCard = true
                )
            ),
            case("One decimal, full stop after the shop", sms("5,3 EUR", "BAR CENTRALE ROMA."), paid("5.3", "BAR CENTRALE ROMA")),
            case("Thousands", sms("1.234,56 EUR", "NEGOZIO"), paid("1234.56", "NEGOZIO")),
            case("No decimals", sms("20 EUR", "NEGOZIO"), paid("20", "NEGOZIO")),
            case("Another currency", sms("12,50 USD", "ONLINE SHOP"), paid("12.50", "ONLINE SHOP", currency = "USD")),
            case("Shop name with a promo word", sms("9,90 EUR", "Win Coffee Shop"), paid("9.90", "Win Coffee Shop")),
            case("No Info at the end", "Fineco - SMS Gratuito: Autorizzato utilizzo Carta ***1234 Importo: 6,01 EUR, per: NEGOZIO.", paid("6.01", "NEGOZIO")),
            case("Long run of spaces", sms("6,01 EUR", "NEGOZIO" + " ".repeat(20_000)), paid("6.01", "NEGOZIO")),
            case("Masked card digits", sms("6,01 EUR", "NEGOZIO", card = "***XXXX"), paid("6.01", "NEGOZIO", card = null)),
            ignored("Declined payment", "Fineco - SMS Gratuito: Non autorizzato utilizzo Carta ***1234 Importo: 6,01 EUR, per: NEGOZIO Info: 0200000000"),
            ignored("Code", "Fineco - SMS Gratuito: il codice per autorizzare il pagamento di 6,01 EUR e' 000000"),
            ignored("Dot decimals are not guessed", sms("5.30 EUR", "NEGOZIO"))
        ),
        handleCases = listOf("Fineco" to true, "FINECO" to true, "Finecobank-x" to false, "UNKNOWN" to false),
        suiteName = "Fineco Parser"
    )

    @Test
    fun `a payment abroad keeps the account in euro`() {
        val parsed = FinecoBankParser().parse(sms("12,50 USD", "ONLINE SHOP"), "Fineco", 0L)!!
        assertEquals("USD" to "EUR", parsed.currency to parsed.accountCurrency)
    }

    @TestFactory
    fun `factory resolves fineco`(): List<DynamicTest> = ParserTestUtils.runFactoryTestSuite(
        listOf(
            SimpleTestCase(
                bankName = "Fineco", sender = "Fineco", currency = "EUR", shouldHandle = true,
                message = sms("6,01 EUR", "SumUp Bar Centrale"), expected = paid("6.01", "SumUp Bar Centrale")
            )
        ),
        "Fineco factory tests"
    )
}
