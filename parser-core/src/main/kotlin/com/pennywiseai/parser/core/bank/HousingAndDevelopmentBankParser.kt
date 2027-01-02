package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType

/**
 * Parser for Housing & Development Bank (HDB, Egypt) SMS messages.
 *
 * Only its two InstaPay (IPN) transfer notices are accepted; anything else returns null.
 * They never name the account, so accountLast4 is always null.
 *
 * - Sent (EXPENSE), names no recipient:
 *   "Dear Valued Customer, your IPN Transfer of EGP <amt> with transaction no. <ref> on <yyyy-mm-dd> is done successfully, ..."
 * - Received (INCOME):
 *   "Dear Valued Customer, you have received an IPN Transfer of EGP <amt> from <name> with transaction no. <ref> on <yyyy-mm-dd>. ..."
 *
 * Sender patterns: "HDB t 19995". A bare "HDB" is not claimed, as it is also the name of an
 * Indian lender (HDB Financial Services).
 */
class HousingAndDevelopmentBankParser : BankParser() {

    override fun getBankName() = "Housing & Development Bank"

    override fun getCurrency() = "EGP"

    override fun canHandle(sender: String): Boolean =
        sender.uppercase().replace(SENDER_SEPARATORS, "") == "HDBT19995"

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        val body = smsBody.replace(INVISIBLE_MARKS, "").replace(SPACES, " ").trim()
        val sent = SENT.find(body)
        val m = sent ?: RECEIVED.find(body) ?: return null
        return ParsedTransaction(
            amount = m.groups["amt"]!!.value.replace(",", "").toBigDecimalOrNull() ?: return null,
            type = if (sent != null) TransactionType.EXPENSE else TransactionType.INCOME,
            merchant = if (sent != null) "InstaPay Transfer" else m.groups["m"]!!.value,
            reference = m.groups["ref"]!!.value,
            accountLast4 = null,
            balance = null,
            smsBody = smsBody,
            sender = sender,
            timestamp = timestamp,
            bankName = getBankName(),
            currency = getCurrency()
        )
    }

    private companion object {
        const val AMT = """EGP ?(?<amt>\d[\d,]*(?:\.\d+)?)"""
        const val REF = """with transaction no\. (?<ref>\w+) on \d{4}-\d{2}-\d{2}"""

        val SENT = Regex("""^Dear Valued Customer, your IPN Transfer of $AMT $REF is done successfully""")
        val RECEIVED = Regex("""^Dear Valued Customer, you have received an IPN Transfer of $AMT from (?<m>.+?) $REF""")

        val SENDER_SEPARATORS = Regex("""[\s\-_]""")
        val SPACES = Regex("""[\s\u00A0]+""")
        val INVISIBLE_MARKS = Regex("[\u061C\u200B-\u200F\u202A-\u202E\u2066-\u2069]")
    }
}
