package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType

/**
 * Parser for Egypt Post (البريد المصري) SMS messages.
 *
 * Only card purchases are accepted; anything else returns null, so its "WIN" rewards
 * messages ("لقد تم إضافة 10 وين ...") are ignored.
 *
 * - Card purchase (EXPENSE), with or without the balance left:
 *   "تم خصم <amt>EGP من البطاقة رقم <last4> عند <merchant> يوم <dd-mm> الساعة <hh:mm> المتاح <bal> جم ..."
 *   "تم خصم <amt>USD من بطاقة الخصم المباشر رقم <last4> عند <merchant> يوم <dd-mm> الساعة <hh:mm> ..."
 *
 * Sender patterns: "EGYPT POST"
 */
class EgyptPostParser : BankParser() {

    override fun getBankName() = "Egypt Post"

    override fun getCurrency() = "EGP"

    override fun canHandle(sender: String): Boolean =
        sender.uppercase().replace(SENDER_SEPARATORS, "") == "EGYPTPOST"

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        // Arabic SMS often carry invisible marks around numbers and dates.
        val body = smsBody.replace(INVISIBLE_MARKS, "").replace(SPACES, " ").trim()
        val m = PURCHASE.find(body) ?: return null
        val currency = m.groups["cur"]!!.value
        val balance = m.groups["bal"]?.value?.replace(",", "")?.toBigDecimalOrNull()
        return ParsedTransaction(
            amount = m.groups["amt"]!!.value.replace(",", "").toBigDecimalOrNull() ?: return null,
            type = TransactionType.EXPENSE,
            merchant = m.groups["m"]!!.value,
            reference = null,
            accountLast4 = m.groups["card"]!!.value,
            balance = balance,
            smsBody = smsBody,
            sender = sender,
            timestamp = timestamp,
            bankName = getBankName(),
            isFromCard = true,
            currency = currency,
            // The balance is always in pounds, so a dollar purchase that states it belongs to
            // an EGP account. Without it the card may draw on a dollar account.
            accountCurrency = if (balance != null && currency != getCurrency()) getCurrency() else null
        )
    }

    private companion object {
        val PURCHASE = Regex(
            """^تم خصم (?<amt>\d[\d,]*(?:\.\d+)?) ?(?<cur>[A-Z]{3}) من (?:البطاقة|بطاقة الخصم المباشر) رقم (?<card>\d{4}) """ +
                """عند (?<m>.+?) يوم \d{1,2}-\d{1,2} الساعة \d{1,2}:\d{2}(?: المتاح (?<bal>[\d,]*\.?\d+) جم)?"""
        )

        val SENDER_SEPARATORS = Regex("""[\s\-_]""")
        val SPACES = Regex("""[\s\u00A0]+""")
        val INVISIBLE_MARKS = Regex("[\u061C\u200B-\u200F\u202A-\u202E\u2066-\u2069]")
    }
}
