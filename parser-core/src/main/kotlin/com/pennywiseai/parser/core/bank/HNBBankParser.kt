package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType

/**
 * Parser for Hatton National Bank (HNB, Sri Lanka) SMS alerts.
 *
 * Sender: "HNB". Only the debit templates below are known, so only those parse;
 * anything else (OTPs, promos, credits in an unseen format) returns null.
 *
 * Card purchase at a terminal (PURCHASE) and card-not-present (INTERNET) alerts
 * share one layout. The label before the account differs ("Debit account:" vs
 * "Account:") and the INTERNET form has no space after "ALERT:":
 * - "HNB SMS ALERT: PURCHASE, Debit account:0123***4567,Location:DEMO SHOP - CCC, LK,
 *    Amount(Approx.):3000.00 LKR,Av.Bal:85472.75 LKR,Date:15.11.26,Time:15:43, Hot Line:..."
 * - "HNB SMS ALERT:INTERNET, Account:0123***4567,Location:Demo Online Store, US,
 *    Amount(Approx.):550.00 LKR,Av.Bal:79394.43 LKR,Date:16.11.26,Time:17:39, Hot Line:..."
 *
 * The Location is padded with spaces before the comma and ends in a country code,
 * both of which are removed from the merchant. A foreign merchant is still charged
 * in LKR ("Amount(Approx.)"); the currency token after the amount is read rather
 * than assumed, so a foreign-currency amount would keep its own code.
 *
 * ATM withdrawal e-receipt (multi-line):
 * - "HNB ATM Withdrawal e-Receipt\nAmt(Approx.):  1000.00 LKR\nA/C: 0123***4567\n
 *    Txn Fee: 5.00LKR\nLocation: ...\nTxn No: 1234567890\nAvl Bal: 91518.75 LKR ..."
 * The amount is the stated "Amt" only. The bank debits "Txn Fee" separately and
 * ParsedTransaction has no fee field, so the fee is not folded into the amount.
 * The merchant is the generic "ATM Withdrawal" (the location is a branch, not a
 * payee), the same label most other parsers use.
 *
 * The masked number is an account ("Debit account"/"A/C"), not a card, so
 * [ParsedTransaction.isFromCard] stays false and the balance belongs to that account.
 * (Digits in the samples are synthetic.)
 */
class HNBBankParser : BankParser() {

    override fun getBankName() = "Hatton National Bank"

    override fun getCurrency() = "LKR"

    override fun canHandle(sender: String): Boolean {
        // Exact match after dropping case and separators, so "HNBX" (and any other
        // sender merely containing "HNB") is not claimed.
        return sender.uppercase().replace(SENDER_SEPARATOR, "") == "HNB"
    }

    // A comma counts only between digits, so "79394,Date" stops before the delimiter.
    private val amountValue = """[0-9](?:[0-9]|,(?=[0-9]))*(?:\.\d+)?"""

    // "[ \t]*" (not "\s*") before the currency so a missing code never swallows the next line.
    private val cardPattern = Regex(
        """HNB\s+SMS\s+ALERT\s*:\s*(?:PURCHASE|INTERNET)\s*,\s*(?:Debit\s+)?Account\s*:\s*(?<acct>[0-9*Xx]*\d{4})\s*,""" +
            """\s*Location\s*:\s*(?<loc>.+?)(?:\s*,\s*[A-Za-z]{2,3})?\s*,\s*""" +
            """Amount\(Approx\.\)\s*:\s*(?<amount>$amountValue)[ \t]*(?<cur>[A-Za-z]{3})?[ \t]*,""" +
            """\s*Av\.?\s*Bal\s*:\s*(?<bal>$amountValue)[ \t]*(?:(?<balcur>[A-Z]{3})\b)?""",
        RegexOption.IGNORE_CASE
    )

    private val atmHeader = Regex("""HNB\s+ATM\s+Withdrawal\s+e-Receipt""", RegexOption.IGNORE_CASE)

    private val atmAmount = Regex(
        """Amt\(Approx\.\)\s*:\s*(?<amount>$amountValue)[ \t]*(?<cur>[A-Za-z]{3})?""",
        RegexOption.IGNORE_CASE
    )

    private val atmAccount = Regex("""A/C\s*:\s*(?<acct>[0-9*Xx]*\d{4})""", RegexOption.IGNORE_CASE)

    private val atmBalance = Regex("""Avl\s*Bal\s*:\s*(?<bal>$amountValue)[ \t]*(?:(?<balcur>[A-Za-z]{3})\b)?""", RegexOption.IGNORE_CASE)

    private val atmReference = Regex("""Txn\s*No\s*:\s*(?<ref>[A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        cardPattern.find(smsBody)?.let { m ->
            return build(
                amount = m.groups["amount"]!!.value,
                currencyToken = m.groups["cur"]?.value,
                merchant = m.groups["loc"]!!.value.trim().ifEmpty { null },
                reference = null,
                account = m.groups["acct"]!!.value,
                balance = m.groups["bal"]!!.value,
                balanceCurrency = m.groups["balcur"]?.value,
                smsBody = smsBody,
                sender = sender,
                timestamp = timestamp
            )
        }

        if (atmHeader.containsMatchIn(smsBody)) {
            val amount = atmAmount.find(smsBody) ?: return null
            return build(
                amount = amount.groups["amount"]!!.value,
                currencyToken = amount.groups["cur"]?.value,
                merchant = "ATM Withdrawal",
                reference = atmReference.find(smsBody)?.groups?.get("ref")?.value,
                account = atmAccount.find(smsBody)?.groups?.get("acct")?.value,
                balance = atmBalance.find(smsBody)?.groups?.get("bal")?.value,
                balanceCurrency = atmBalance.find(smsBody)?.groups?.get("balcur")?.value,
                smsBody = smsBody,
                sender = sender,
                timestamp = timestamp
            )
        }

        return null
    }

    private fun build(
        amount: String,
        currencyToken: String?,
        merchant: String?,
        reference: String?,
        account: String?,
        balance: String?,
        balanceCurrency: String?,
        smsBody: String,
        sender: String,
        timestamp: Long
    ): ParsedTransaction? {
        val parsedAmount = amount.replace(",", "").toBigDecimalOrNull() ?: return null
        // Only an upper-case 3-letter token is a currency code; anything else
        // falls back to the bank's home currency.
        val currency = currencyToken?.takeIf { it == it.uppercase() } ?: getCurrency()
        // The balance is in the account's currency, which can differ from a foreign
        // purchase's ("12.50 USD ... Av.Bal:79394.43 LKR"); null when they match.
        val accountCurrency = (balanceCurrency?.uppercase() ?: getCurrency()).takeIf { it != currency }
        return ParsedTransaction(
            amount = parsedAmount,
            type = TransactionType.EXPENSE,
            merchant = merchant,
            reference = reference,
            accountLast4 = account?.takeLast(4),
            balance = balance?.replace(",", "")?.toBigDecimalOrNull(),
            smsBody = smsBody,
            sender = sender,
            timestamp = timestamp,
            bankName = getBankName(),
            isFromCard = false,
            currency = currency,
            accountCurrency = accountCurrency
        )
    }

    private companion object {
        val SENDER_SEPARATOR = Regex("""[\s_-]""")
    }
}
