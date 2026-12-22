package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for Fineco (Italy) SMS messages (#1832). Sender: Fineco.
 *
 * One format so far, a card payment being authorised:
 * "Fineco - SMS Gratuito: Autorizzato utilizzo Carta ***1234 Importo: 6,01 EUR, per: SHOP Info: 0200000000"
 *
 * The SMS doesn't say whether the card is debit or credit, so it's booked as an expense.
 */
class FinecoBankParser : BankParser() {

    override fun getBankName() = "Fineco"

    override fun getCurrency() = "EUR"

    override fun canHandle(sender: String): Boolean = sender.trim().equals("Fineco", ignoreCase = true)

    // Not isNonTransactionMessage: its word filters ("offer", "win ") would drop a payment by its shop's name.
    override fun isTransactionMessage(message: String): Boolean = CARD_PAYMENT.containsMatchIn(message)

    override fun extractAmount(message: String): BigDecimal? {
        val (whole, decimals) = AMOUNT.find(message)?.destructured ?: return null
        return listOf(whole.replace(".", ""), decimals).filter { it.isNotEmpty() }.joinToString(".").toBigDecimalOrNull()
    }

    override fun transactionCurrency(message: String): String =
        AMOUNT.find(message)?.groupValues?.get(3)?.uppercase() ?: getCurrency()

    // A first payment abroad must not open the card's account in that currency.
    override fun accountCurrency(message: String): String = getCurrency()

    override fun extractTransactionType(message: String): TransactionType = TransactionType.EXPENSE

    override fun extractMerchant(message: String, sender: String): String? {
        // Cut with plain string steps: one lazy pattern over "per: ... Info:" is quadratic on a long run of spaces.
        val label = SHOP_LABEL.find(message) ?: return null
        val line = message.substring(label.range.last + 1).lineSequence().first()
        val shop = INFO_LABEL.find(line)?.let { line.substring(0, it.range.first) } ?: line
        return cleanMerchantName(shop.trim().removeSuffix(".").trim()).takeIf(::isValidMerchantName)
    }

    override fun extractAccountLast4(message: String): String? = CARD_PAYMENT.find(message)?.groupValues?.get(1)?.ifEmpty { null }

    override fun extractReference(message: String): String? = null

    override fun extractBalance(message: String): BigDecimal? = null

    override fun detectIsCard(message: String): Boolean = true

    private companion object {
        // From the start of the text or after the "SMS Gratuito:" prefix, so "Non autorizzato utilizzo Carta" isn't a payment.
        val CARD_PAYMENT = Regex("""(?:^|:)\s*Autorizzato\s+utilizzo\s+Carta\b\s*\**(\d{4})?""", RegexOption.IGNORE_CASE)

        // Italian figures: "1.234,56", and "5,3" for 5.30. A dot only ever separates thousands.
        val AMOUNT = Regex("""Importo:\s*(\d{1,3}(?:\.\d{3})+|\d+)(?:,(\d{1,2}))?\s*([A-Z]{3})\b""", RegexOption.IGNORE_CASE)
        val SHOP_LABEL = Regex("""\bper:""", RegexOption.IGNORE_CASE)
        val INFO_LABEL = Regex("""\bInfo:""", RegexOption.IGNORE_CASE)
    }
}
