package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for CIB (Commercial International Bank) Egypt SMS messages
 *
 * Supported formats:
 * - Credit card charges: (CREDIT) "Your credit card ending with#8016 was charged for EGP 118.00 at SAOOD MARKET on 24/11/25 at 18:27"
 * - Credit card refunds: "The transaction on your credit card#8016 from ORACLE IRELAND with EUR .93 on 15/11/25 at 05:14 has been refunded"
 *
 * Arabic formats (shape templates, see [arabicShapes]; anything else in Arabic is ignored, so
 * refund *requests* ("تم استلام الطلب لرد مبلغ"), declined transactions and promotions are skipped):
 * - InstaPay (IPN) debit: "تم خصم مبلغ EGP <amt> من حساب ****<acct> عبر شبكة المدفوعات اللحظية (IPN) ... إلى <name> برقم مرجعي <ref>"
 * - Instant transfer received: "تم تنفيذ تحويل لحظي بمبلغ <amt> جم إلى حسابك المنتهي بـ ****<acct> من <name> برقم مرجعي <ref>"
 * - Instant transfer sent: "تم تنفيذ تحويل لحظي بمبلغ <amt> جم من حسابك المنتهي بـ ****<acct> برقم مرجعي <ref>"
 * - Instant purchase: "تم تنفيذ عملية شراء لحظي من حسابك المنتهي بـ ****<acct> بمبلغ <amt> جم من <merchant> برقم مرجعي <ref> ... الرصيد المتاح <bal> جم"
 * - Credit card refund: "لقد تم رد EGP<amt> على بطاقتكم الائتمانية المنتهية بـ# <last4> من <merchant> ."
 * - Debit card withdrawal: "تم سحب مبلغ EGP <amt> من بطاقة الخصم المباشر المنتهية بـ **<last4> من <place> في <date> ، الرصيد المتاح EGP <bal>"
 *
 * Sender patterns: CIB
 */
class CIBEgyptParser : BankParser() {

    override fun getBankName() = "CIB Egypt"

    override fun getCurrency() = "EGP"

    private data class Shape(
        val regex: Regex,
        val type: TransactionType,
        val isFromCard: Boolean = false,
        // Credit cards settle in EGP; a debit card follows its linked account, which may
        // be a USD/EUR account, so only credit-card shapes may force the EGP account currency.
        val isCreditCard: Boolean = false,
        // Used when the message names no counterparty (or the shape doesn't capture one).
        val label: String? = null,
        // Cash taken out with the card: the merchant must read as an ATM withdrawal so the
        // app can book it as a transfer to the user's Cash wallet instead of spending.
        val isCashWithdrawal: Boolean = false
    )

    // Every regex defines "amt", "cur" and "acct"; "m" (counterparty) is optional.
    private val arabicShapes = listOf(
        Shape(
            Regex("""${WORD_START}تم\s+خصم\s+مبلغ\s+(?<cur>[A-Z]{3})\s*$AMT\s+من\s+حساب\s*(?<acct>[*Xx\d]+)(?:.*?\s[إا]لى\s+(?<m>.+?)\s+برقم\s+مرجعي)?"""),
            TransactionType.EXPENSE,
            label = "Account Debit"
        ),
        Shape(
            Regex("""${WORD_START}تم\s+تنفيذ\s+تحويل\s+لحظي\s+بمبلغ\s+$AMT\s*$CUR\s+[إا]لى\s+حسابك\s+المنتهي\s+$ENDING\s*(?<acct>[*Xx\d]+)(?:\s+من\s+(?<m>.+?)\s+برقم\s+مرجعي)?"""),
            TransactionType.INCOME,
            label = "InstaPay Transfer"
        ),
        Shape(
            Regex("""${WORD_START}تم\s+تنفيذ\s+تحويل\s+لحظي\s+بمبلغ\s+$AMT\s*$CUR\s+من\s+حسابك\s+المنتهي\s+$ENDING\s*(?<acct>[*Xx\d]+)(?:\s+[إا]لى\s+(?<m>.+?)\s+برقم\s+مرجعي)?"""),
            TransactionType.EXPENSE,
            label = "InstaPay Transfer"
        ),
        Shape(
            Regex("""${WORD_START}تم\s+تنفيذ\s+عملية\s+شراء\s+لحظي\s+من\s+حسابك\s+المنتهي\s+$ENDING\s*(?<acct>[*Xx\d]+)\s+بمبلغ\s+$AMT\s*$CUR(?:\s+من\s+(?<m>.+?)\s+برقم\s+مرجعي)?"""),
            TransactionType.EXPENSE,
            label = "Instant Purchase"
        ),
        Shape(
            Regex("""${WORD_START}تم\s+رد\s+(?<cur>[A-Z]{3})\s*$AMT\s+على\s+بطاقتكم\s+الائتمانية\s+المنتهية\s+$ENDING\s*#?\s*(?<acct>[*Xx\d]+)(?:\s+من\s+(?<m>.+?)>?\s*\.(?:\s|$))?"""),
            TransactionType.INCOME,
            isFromCard = true,
            isCreditCard = true,
            label = "Card Refund"
        ),
        Shape(
            Regex("""${WORD_START}تم\s+سحب\s+مبلغ\s+(?<cur>[A-Z]{3})\s*$AMT\s+من\s+بطاقة\s+الخصم\s+المباشر\s+المنتهية\s+$ENDING\s*(?<acct>[*Xx\d]+)(?:\s+من\s+(?<m>.+?)\s+في\s+\d)?"""),
            TransactionType.EXPENSE,
            isFromCard = true,
            label = ATM_WITHDRAWAL,
            isCashWithdrawal = true
        ),
    )

    private val arabicReference = Regex("""برقم\s+مرجعي\s+([A-Za-z0-9]+)""")
    private val arabicBalance = Regex("""الرصيد\s+المتاح\s+(?:[A-Z]{3}\s*)?([\d,]+(?:\.\d+)?)""")

    private fun parseArabic(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        // Arabic SMS often carry invisible direction marks (including the Arabic letter mark
        // U+061C) around numbers and dates; left in, they break matches and the negation guard.
        val body = smsBody.replace(DIRECTION_MARKS, "")
        // "لم يكن قد تم خصم" ("had not been debited"): "تم" starts a word here, so WORD_START can't catch it.
        if (NEGATED_PAST.containsMatchIn(body)) return null
        for (shape in arabicShapes) {
            val m = shape.regex.find(body) ?: continue
            val amount = m.groups["amt"]!!.value.replace(",", "").toBigDecimalOrNull() ?: return null
            val currency = m.groups["cur"]!!.value.takeIf { it.matches(ISO_CODE) } ?: getCurrency()
            val counterparty = m.groups["m"]?.value?.trim()?.trimEnd('>')?.trim()?.ifEmpty { null }
            return ParsedTransaction(
                amount = amount,
                type = shape.type,
                merchant = if (shape.isCashWithdrawal) atmMerchant(counterparty) else counterparty ?: shape.label,
                reference = arabicReference.find(body)?.groupValues?.get(1),
                accountLast4 = m.groups["acct"]!!.value.filter { it.isDigit() }.takeLast(4).ifEmpty { null },
                balance = arabicBalance.find(body)?.groupValues?.get(1)?.replace(",", "")?.toBigDecimalOrNull(),
                smsBody = smsBody,
                sender = sender,
                timestamp = timestamp,
                bankName = getBankName(),
                isFromCard = shape.isFromCard,
                currency = currency,
                // A credit card settles in EGP: a foreign-currency refund must not create
                // (or re-currency) the card account in that currency. Account and debit-card
                // notices quote the linked account's own currency, so they leave this null.
                accountCurrency = if (shape.isCreditCard && currency != getCurrency()) getCurrency() else null
            )
        }
        return null
    }

    // CIB names the branch or machine the cash came from ("CIB <branch> BR"), which
    // rarely says "ATM": prefix it so every withdrawal is recognisably ATM cash.
    private fun atmMerchant(place: String?): String = when {
        place == null -> ATM_WITHDRAWAL
        ATM_WORD.containsMatchIn(place) -> place
        else -> "ATM - $place"
    }

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        if (isOtp(smsBody)) return null
        parseArabic(smsBody, sender, timestamp)?.let { return it }

        // Skip non-transaction messages
        if (!isTransactionMessage(smsBody)) {
            return null
        }

        val amount = extractAmount(smsBody)
        if (amount == null) {
            return null
        }

        val type = extractTransactionType(smsBody)
        if (type == null) {
            return null
        }

        // CIB supports international transactions, so extract currency from message
        val currency = extractCurrency(smsBody) ?: getCurrency()
        val account = extractAccountLast4(smsBody)
        val card = ENGLISH_CARD_CHARGE.find(smsBody)?.groupValues?.get(1)
        val reportedCredit = if (type == TransactionType.CREDIT && amount > BigDecimal.ZERO && card != null && card == account) {
            labeledCardAvailability(smsBody, AVAILABLE_CREDIT_LABEL, "EGP")
        } else null

        return ParsedTransaction(
            amount = amount,
            type = type,
            merchant = extractMerchant(smsBody, sender),
            reference = extractReference(smsBody),
            accountLast4 = account,
            balance = extractBalance(smsBody),
            creditLimit = extractAvailableLimit(smsBody),
            smsBody = smsBody,
            sender = sender,
            timestamp = timestamp,
            bankName = getBankName(),
            isFromCard = detectIsCard(smsBody),
            currency = currency,
            // A credit card settles in EGP: a foreign-currency charge must not create (or
            // re-currency) the card account in that currency, as in the Arabic shapes.
            accountCurrency = if (type == TransactionType.CREDIT && currency != getCurrency()) getCurrency() else null,
            reportedAvailableCredit = reportedCredit
        )
    }

    override fun canHandle(sender: String): Boolean {
        val normalizedSender = sender.uppercase()
        return normalizedSender.contains("CIB")
    }

    override fun isTransactionMessage(message: String): Boolean {
        if (isOtp(message)) return false
        val lowerMessage = message.lowercase()

        // CIB specific transaction keywords
        val cibKeywords = listOf(
            "was charged",
            "was debited",
            "was spent",
            "has been refunded",
            "credited"
        )

        return cibKeywords.any { lowerMessage.contains(it) }
    }

    private fun isOtp(message: String): Boolean {
        // Strip direction marks first: "O\u200FTP" must still read as "OTP".
        val lowerMessage = message.replace(DIRECTION_MARKS, "").lowercase()
        // Whole word: a merchant like "HOTPOINT" must not read as an OTP.
        return OTP_WORD.containsMatchIn(lowerMessage) ||
            lowerMessage.contains("one time password") ||
            lowerMessage.contains("verification code")
    }

    override fun extractTransactionType(message: String): TransactionType? {
        val lowerMessage = message.lowercase()
        val charge = CHARGE_VERB.find(lowerMessage)

        return when {
            // Refund is income
            lowerMessage.contains("has been refunded") -> TransactionType.INCOME
            lowerMessage.contains("refunded") -> TransactionType.INCOME

            // A charge on a credit card adds to the card's debt (CREDIT); any other
            // charge spends the account's own money (EXPENSE). Only the text before the
            // verb names the charged card: a merchant like "CREDIT CARD SERVICES" comes after.
            charge != null && CREDIT_CARD.containsMatchIn(lowerMessage.substring(0, charge.range.first)) ->
                TransactionType.CREDIT
            charge != null -> TransactionType.EXPENSE

            // Credits are income
            lowerMessage.contains("credited") -> TransactionType.INCOME

            else -> super.extractTransactionType(message)
        }
    }

    override fun extractAmount(message: String): BigDecimal? {
        // Pattern 1: Credit card charge - "for EGP 118.00" or "for EUR 1,234.56"
        val chargePattern = Regex(
            """(?:for|with)\s+([A-Z]{3})\s+([0-9,]*\.?\d+)""",
            RegexOption.IGNORE_CASE
        )
        chargePattern.find(message)?.let { match ->
            val amountStr = match.groupValues[2].replace(",", "")
            return try {
                BigDecimal(amountStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        return super.extractAmount(message)
    }

    override fun extractCurrency(message: String): String? {
        // Pattern: "for EGP 118.00" or "with EUR .93"
        val currencyPattern = Regex(
            """(?:for|with)\s+([A-Z]{3})\s+[0-9,]*\.?\d+""",
            RegexOption.IGNORE_CASE
        )
        currencyPattern.find(message)?.let { match ->
            return match.groupValues[1].uppercase()
        }

        return super.extractCurrency(message)
    }

    override fun extractAccountLast4(message: String): String? {
        super.extractAccountLast4(message)?.let { return it }
        // Pattern 1: "credit card ending with#8016" or "credit card#8016"
        val cardEndingPattern = Regex(
            """(?:credit\s+card|card)\s*(?:ending\s+with)?#(\d{4})""",
            RegexOption.IGNORE_CASE
        )
        cardEndingPattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        return null
    }

    override fun extractMerchant(message: String, sender: String): String? {
        val lowerMessage = message.lowercase()

        // Pattern 1: Charge transaction - "at SAOOD MARKET on"
        chargeMerchant(message)?.let { name ->
            val merchant = cleanMerchantName(name)
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 2: Refund transaction - "from ORACLE IRELAND with"
        if (lowerMessage.contains("refunded")) {
            val fromMerchantPattern = Regex(
                """from\s+([A-Z0-9\s\/&\-]+?)\s+with\s+[A-Z]{3}""",
                RegexOption.IGNORE_CASE
            )
            fromMerchantPattern.find(message)?.let { match ->
                val merchant = cleanMerchantName(match.groupValues[1].trim())
                if (isValidMerchantName(merchant)) {
                    return merchant
                }
            }
        }

        return super.extractMerchant(message, sender)
    }

    /**
     * The name after the first "at" that follows the charge verb, up to "on <date>".
     * Only that "at" is tried, so a later sentence can never supply the merchant.
     * Dots belong to a name ("NETFLIX.COM", "C.I.B <BRANCH> BR."), a trailing one
     * is dropped, and a dot before a space ends the sentence: no name then.
     */
    private fun chargeMerchant(message: String): String? {
        val verb = CHARGE_VERB_ANY_CASE.find(message) ?: return null
        val at = AT_WORD.find(message, verb.range.last + 1) ?: return null
        // The charge sentence ended before this "at": it belongs to a later sentence.
        if (SENTENCE_BREAK.containsMatchIn(message.substring(verb.range.last + 1, at.range.first))) return null
        val name = CHARGE_MERCHANT.matchAt(message, at.range.last + 1)?.groupValues?.get(1)?.trim()
        return name?.takeUnless { SENTENCE_BREAK.containsMatchIn(it) }
    }

    override fun extractAvailableLimit(message: String): BigDecimal? {
        // Pattern: "Card available limit is EGP  10000.21"
        val limitPattern = Regex(
            """(?:Card\s+)?available\s+limit\s+is\s+[A-Z]{3}\s+([0-9,]+(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        limitPattern.find(message)?.let { match ->
            val limitStr = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(limitStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        return super.extractAvailableLimit(message)
    }

    override fun detectIsCard(message: String): Boolean {
        val lowerMessage = message.lowercase()

        // CIB messages explicitly mention credit card
        return lowerMessage.contains("credit card") ||
            lowerMessage.contains("debit card") ||
            lowerMessage.contains("card ending") ||
            lowerMessage.contains("card#")
    }

    private companion object {
        val CHARGE_VERB = Regex("""\bwas\s+(?:charged|debited|spent)\b""")
        val CHARGE_VERB_ANY_CASE = Regex(CHARGE_VERB.pattern, RegexOption.IGNORE_CASE)
        val AT_WORD = Regex("""\bat\s+""", RegexOption.IGNORE_CASE)

        // One character class, not an alternation: Java matches it without a stack
        // frame per character, so a long name can't overflow.
        val CHARGE_MERCHANT = Regex("""([A-Z0-9\s/&\-.]+?)\.?\s+on\s+\d""", RegexOption.IGNORE_CASE)
        val SENTENCE_BREAK = Regex("""\.\s""")
        val CREDIT_CARD = Regex("""\bcredit\s+card\b""")
        val ENGLISH_CARD_CHARGE = Regex(
            """^\s*Your\s+credit\s+card\s+ending\s+with\s*#\s*([0-9]{4})\s+was\s+charged\s+for\b""",
            RegexOption.IGNORE_CASE
        )
        val AVAILABLE_CREDIT_LABEL = Regex("""\bCard\s+available\s+limit\s+is\b""", RegexOption.IGNORE_CASE)
        const val AMT = """(?<amt>[\d,]+(?:\.\d+)?)"""
        // "تم" must start a word, optionally with the conjunction "و" attached ("وتم خصم"):
        // "لم يتم خصم" / "لم يتم تنفيذ" ("was not debited/executed") contain "تم ..." inside
        // "يتم" and must not match, nor when the "ي" carries a vowel mark (U+064B-U+0652).
        const val WORD_START = """(?<![ء-ي\u064B-\u0652])و?"""
        // Amounts after the number: the Arabic tokens mean EGP.
        const val CUR = """(?<cur>جم|جنيه|EGP)"""
        // "المنتهي بـ" / "المنتهية ب" ("ending with"), with or without the tatweel.
        const val ENDING = """بـ?"""
        val ISO_CODE = Regex("""[A-Z]{3}""")
        val OTP_WORD = Regex("""\botp\b""")
        val ATM_WORD = Regex("""\bATM\b""", RegexOption.IGNORE_CASE)
        const val ATM_WITHDRAWAL = "ATM Withdrawal"
        val NEGATED_PAST = Regex("""لم\s+يكن\s+(?:قد\s+)?تم""")
        val DIRECTION_MARKS = Regex("[\u061C\u200E\u200F\u202A-\u202E\u2066-\u2069]")
    }
}
