package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Refah Bank (بانک رفاه کارگران), Iran. Line-based SMS whose amount carries its sign at the end:
 *
 *   بانك رفاه
 *   حساب 123456789
 *   واريز30,000,000+
 *   پايا1234567890123456789 <description>
 *   مانده1,401,941,159
 *   5/10/03-13:03
 */
class RefahBankParser : BaseIranianBankParser() {

    override fun getBankName() = "Refah Bank"

    override fun canHandle(sender: String): Boolean =
        sender.uppercase().filter { it.isLetter() } in SENDERS

    // The signed line is the transaction. The description is free text, so the shared keyword
    // lists (which read "پرداخت" as money out) must not decide anything here.
    override fun isTransactionMessage(message: String): Boolean = SIGNED_AMOUNT.containsMatchIn(message)

    override fun extractAmount(message: String): BigDecimal? =
        SIGNED_AMOUNT.find(message)?.let { BigDecimal(it.groupValues[1].replace(",", "")) }

    override fun extractTransactionType(message: String): TransactionType? =
        when (SIGNED_AMOUNT.find(message)?.groupValues?.get(2)) {
            "+" -> TransactionType.INCOME
            "-" -> TransactionType.EXPENSE
            else -> null
        }

    override fun extractAccountLast4(message: String): String? =
        ACCOUNT.find(message)?.let { extractLast4Digits(it.groupValues[1]) }

    override fun extractReference(message: String): String? = PAYA.find(message)?.groupValues?.get(1)

    /** The description between the amount and the balance, without the reference and account numbers. */
    override fun extractMerchant(message: String, sender: String): String? =
        DESCRIPTION.find(message)?.groupValues?.get(1)
            ?.replace(PAYA, "")
            ?.replace(ACCOUNT_IN_TEXT, "")
            ?.replace(LONG_NUMBER, "")
            ?.let(::cleanMerchantName)
            ?.takeIf(::isValidMerchantName)

    override fun detectIsCard(message: String): Boolean = false

    private companion object {
        val SENDERS = setOf("REFAHBANK", "BANKREFAH", "REFAH")

        // The bank writes Arabic ي/ك where Persian has ی/ک, so both are accepted.
        val SIGNED_AMOUNT = Regex("""(?m)^[^0-9\n]+([0-9][0-9,]*)([+-])[ \t\r]*$""")
        val ACCOUNT = Regex("""(?m)^[ \t]*حساب[ \t]*([0-9]{4,})""")
        val ACCOUNT_IN_TEXT = Regex("""حساب[ \t]*[0-9]{5,}""")
        val PAYA = Regex("""پا[يی]ا[ \t]*([0-9]{5,})""")
        val LONG_NUMBER = Regex("""[0-9]{5,}""")
        val DESCRIPTION = Regex("""(?m)[0-9][+-][ \t\r]*\n(?!مانده)([^\n]+)\n""")
    }
}
