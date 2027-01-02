package com.pennywiseai.parser.core

import com.pennywiseai.parser.core.bank.BankParserFactory
import java.math.BigDecimal

/**
 * A card's own "payment received" SMS. It is no transaction (the paying account's debit is),
 * so every parser skips it; what it says is which card was paid and how much. [cardLast4] is
 * null when the SMS doesn't name the card.
 */
data class CardPaymentReceipt(val bankName: String, val cardLast4: String?, val amount: BigDecimal, val currency: String) {
    companion object {
        private const val RUPEES = """(?:Rs\.?|INR)\s*([\d,]+(?:\.\d+)?)"""

        // Only wordings seen in a real SMS, each under the bank name its parser gives.
        // Group 1 is the amount, group 2 the card's last 4 where the SMS has it.
        private val FORMATS: Map<String, Regex> = mapOf(
            "ICICI Bank" to """Payment of $RUPEES has been received on your ICICI Bank Credit Card (?:XX)?(\d{4})""",
            "Punjab National Bank" to """$RUPEES(?:/-)? has been received as payment towards your PNB credit card\s+(?:XX)?(\d{4})""",
            "Bank of Baroda" to """Payment of $RUPEES received for your BOBCARD ending (\d{4})""",
            "Slice" to """Repayment of $RUPEES received for the slice credit card""",
            "Banque Saudi Fransi" to """^\s*Credit Card Payment\s+SAR\s*([\d,]+(?:\.\d+)?)\s+Credit Card \*+(\d{4})""",
        ).mapValues { Regex(it.value, RegexOption.IGNORE_CASE) }

        fun parse(sender: String, message: String): CardPaymentReceipt? =
            BankParserFactory.getParsers(sender).firstNotNullOfOrNull { parser ->
                val match = FORMATS[parser.getBankName()]?.find(message)
                val amount = match?.groupValues?.get(1)?.replace(",", "")?.toBigDecimalOrNull()
                amount?.let { CardPaymentReceipt(parser.getBankName(), match.groupValues.getOrNull(2), it, parser.getCurrency()) }
            }
    }
}
