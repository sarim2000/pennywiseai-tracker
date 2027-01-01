package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType

/**
 * Parser for Credit Agricole Egypt SMS messages, Arabic and English.
 *
 * Only the shapes below are accepted, each from the start of the message; anything else
 * returns null, so declined payments ("لم يتم خصم ...", "تم رفض معاملة ..."), payment
 * reminders ("يرجى سداد ...") and codes are ignored. Money paid into the credit card
 * ("أضيف ... إلى بطاقتك") is ignored too: it is a bill payment, not income, and a card first
 * seen through it would be saved as a debit card.
 *
 * "بطاقة" is the credit card: its "الرصيد المتاح" is the limit left to spend. "حساب" is the
 * account, also for purchases with its debit card: the digits are the account's, so those
 * are not card transactions and "الرصيد المتاح" is the balance.
 *
 * - Credit card purchase (CREDIT):
 *   "خصم <amt> جم من بطاقة ***<card> في <dd/mm> <merchant> الرصيد المتاح جم <limit> ..."
 * - Account purchase (EXPENSE):
 *   "خصم <amt> جم من حساب ***<acct> فى <dd/mm> <merchant> الرصيد المتاح جم <bal> ..."
 * - Service fee (EXPENSE): "خصم <amt> جم من حساب ***<acct> في <dd/mm> رسوم <fee>"
 * - Debit through the bank's app (EXPENSE):
 *   "خصم <amt> دولار من حساب ***<acct> فى <dd/mm> <hh:mm> - banki Mobile"
 * - ATM withdrawal (EXPENSE):
 *   "تم خصم <amt> جم من حساب ***<acct> يوم <dd/mm> - سحب banki ATM ... الرصيد المتاح جم <bal>"
 * - Debit at a branch (EXPENSE): "تم خصم <amt> جم من حساب ***<acct> يوم <dd/mm> <hh:mm> - <channel>"
 * - Salary or transfer received (INCOME):
 *   "تم اضافة / تحويل <amt> جم إلى حساب ***<acct> يوم <dd/mm> <hh:mm> - <channel>"
 * - InstaPay (IPN) sent, paid or received (EXPENSE / INCOME):
 *   "Your card/account <acct> was debited by EGP<amt> on <dd/mm> <hh:mm> - IPN transfer to / payment <name> ref <ref>. ..."
 *   "Your card/account <acct> was credited by EGP<amt> on <dd/mm> <hh:mm> - IPN transfer from <name> ref <ref>. ..."
 *
 * Sender patterns: "CA-Egypt"
 */
class CreditAgricoleEgyptParser : BankParser() {

    override fun getBankName() = "Credit Agricole Egypt"

    override fun getCurrency() = "EGP"

    override fun canHandle(sender: String): Boolean =
        sender.uppercase().replace(SENDER_SEPARATORS, "") == "CAEGYPT"

    private data class Shape(
        val regex: Regex,
        val type: TransactionType,
        val isCreditCard: Boolean = false
    )

    // Every regex defines "amt", "cur", "acct" and "m" (the shop, person or channel named).
    private val shapes = listOf(
        Shape(
            Regex("""^خصم $AMT $CUR من بطاقة $ACCT $FI $DAY (?<m>.+?) $AVAILABLE"""),
            TransactionType.CREDIT,
            isCreditCard = true
        ),
        Shape(
            Regex("""^خصم $AMT $CUR من حساب $ACCT $FI $DAY (?<m>.+?) $AVAILABLE"""),
            TransactionType.EXPENSE
        ),
        Shape(
            Regex("""^خصم $AMT $CUR من حساب $ACCT $FI $DAY (?<m>رسوم .+)$"""),
            TransactionType.EXPENSE
        ),
        Shape(
            Regex("""^خصم $AMT $CUR من حساب $ACCT $FI $DAY $TIME ?- ?(?<m>.+)$"""),
            TransactionType.EXPENSE
        ),
        // The merchant keeps the word "ATM", which is how the app recognises cash taken out.
        Shape(
            Regex("""^تم خصم $AMT $CUR من حساب $ACCT يوم $DAY ?- ?سحب (?<m>banki ATM)\b"""),
            TransactionType.EXPENSE
        ),
        Shape(
            Regex("""^تم خصم $AMT $CUR من حساب $ACCT يوم $DAY $TIME ?- ?(?<m>.+)$"""),
            TransactionType.EXPENSE
        ),
        Shape(
            Regex("""^تم (?:اضافة|تحويل) $AMT $CUR إلى حساب $ACCT يوم $DAY $TIME ?- ?(?<m>.+)$"""),
            TransactionType.INCOME
        ),
        Shape(
            Regex("""^Your card/account $ACCT was debited by $EGP ?$AMT on $DAY $TIME - IPN (?:transfer to|payment) (?<m>.+?) $REF"""),
            TransactionType.EXPENSE
        ),
        Shape(
            Regex("""^Your card/account $ACCT was credited by $EGP ?$AMT on $DAY $TIME - IPN transfer from (?<m>.+?) $REF"""),
            TransactionType.INCOME
        ),
    )

    private val availablePattern = Regex("""$AVAILABLE ([\d,]*\.?\d+)""")
    private val referencePattern = Regex("""$REF(\w+)\.""")

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        // Arabic SMS often carry invisible marks around numbers and dates, and this
        // bank pads its messages with extra spaces.
        val body = smsBody.replace(INVISIBLE_MARKS, "").replace(SPACES, " ").trim()
        for (shape in shapes) {
            val m = shape.regex.find(body) ?: continue
            val amount = m.groups["amt"]!!.value.replace(",", "").toBigDecimalOrNull() ?: return null
            val currency = if (m.groups["cur"]!!.value == DOLLAR) "USD" else getCurrency()
            val availableText = availablePattern.find(body)?.groupValues?.get(1)
            val available = availableText?.replace(",", "")?.toBigDecimalOrNull()
            return ParsedTransaction(
                amount = amount,
                type = shape.type,
                merchant = m.groups["m"]!!.value.trim(),
                reference = referencePattern.find(body)?.groupValues?.get(1),
                accountLast4 = m.groups["acct"]!!.value,
                balance = if (shape.isCreditCard) null else available,
                creditLimit = if (shape.isCreditCard) available else null,
                smsBody = smsBody,
                sender = sender,
                timestamp = timestamp,
                bankName = getBankName(),
                isFromCard = shape.isCreditCard,
                currency = currency,
                // The available figure is always in pounds, so a dollar purchase that states it
                // belongs to an EGP account. Without it the account may be a dollar account.
                accountCurrency = if (available != null && currency != getCurrency()) getCurrency() else null,
                reportedAvailableCredit = availableText
                    ?.takeIf { shape.isCreditCard }
                    ?.let { groupedCardAvailability(it, getCurrency()) }
            )
        }
        return null
    }

    private companion object {
        const val AMT = """(?<amt>\d[\d,]*(?:\.\d+)?)"""
        const val DOLLAR = "دولار"
        const val CUR = """(?<cur>جم|$DOLLAR)"""
        const val EGP = """(?<cur>EGP)"""
        const val ACCT = """\**(?<acct>\d{4})"""
        const val DAY = """\d{1,2}/\d{1,2}"""
        const val TIME = """\d{1,2}:\d{2}"""
        const val REF = "ref "

        // "فى" / "في" ("on"), spelled both ways by the bank.
        const val FI = """ف[ىي]"""

        // "Available balance EGP", before the figure.
        const val AVAILABLE = "الرصيد المتاح جم"

        val SENDER_SEPARATORS = Regex("""[\s\-_]""")
        val SPACES = Regex("""[\s\u00A0]+""")
        val INVISIBLE_MARKS = Regex("[\u061C\u200B-\u200F\u202A-\u202E\u2066-\u2069]")
    }
}
