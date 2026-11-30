package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for Banque Misr (Egypt) SMS messages.
 *
 * Only the shapes below are accepted (an allow-list of templates); anything else returns
 * null, so OTPs, BM Pay activation notices, declined payments, card issuance notices,
 * maintenance notices and card statement reminders are ignored.
 *
 * Account notices (Arabic):
 * - InstaPay received (INCOME):
 *   "تم اضافة مبلغ <amt>EGP الى حساب رقم xxx<acct> فى <date> عن طريق التحويل اللحظي"
 * - InstaPay sent (EXPENSE):
 *   "تم تحويل مبلغ <amt>EGP من حساب رقم xxx<acct> فى <date> عن طريق التحويل اللحظي"
 * - Transfer between two accounts (TRANSFER, both legs recorded):
 *   "تم تحويل مبلغ <amt>EGP من حساب رقم xxx<from> الى حساب رقم xxx<to> فى <date>"
 * - Transfer to an IBAN (EXPENSE):
 *   "تم تحويل مبلغ <amt>EGP من حساب رقم xxx<acct> الى حساب رقم <IBAN> فى <date>"
 * - Payment to a credit / prepaid card (TRANSFER out of the account):
 *   "تم تحويل مبلغ <amt>EGP من حساب رقم xxx<acct> الى كارت ائتمان / مسبق الدفع فى <date>"
 * - That payment cancelled (TRANSFER back into the account):
 *   "تم الغاء تحويل مبلغ <amt>EGP من حساب رقم xxx<acct> الى كارت ائتمان / مسبق الدفع فى <date>"
 *
 * Card notices:
 * - Credit card purchase, Arabic (CREDIT): "... بطاقة بنك مصر الائتمانية *****<last4>، تم خصم
 *   مبلغ EGP <amt> في <merchant> بتاريخ <date>، الرصيدالمتاحEGP <limit>"
 * - Credit card deposit, Arabic (INCOME): "... بطاقة بنك مصر الائتمانية ****<last4> تم ايداع
 *   <amt> EGP فى <channel> يوم <date> متاح الان EGP <limit>"
 * - Card spend, English (CREDIT for "BM credit card", EXPENSE for a "BM card"):
 *   "Thank you for using BM [credit] card ****<last4> now debited by <CUR> <amt> at|on
 *   <merchant> on <date>, available now EGP <available>"
 *
 * Sender patterns: "Banque Misr"
 */
class BanqueMisrParser : BankParser() {

    override fun getBankName() = "Banque Misr"

    override fun getCurrency() = "EGP"

    override fun canHandle(sender: String): Boolean {
        val normalized = sender.uppercase().replace(SENDER_SEPARATORS, "")
        return normalized.contains("BANQUEMISR")
    }

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        // Arabic SMS often carry invisible direction marks (including the Arabic letter mark
        // U+061C) around numbers and dates; left in, they break matches and the negation guard.
        // Vowel marks are dropped too, so "لم يَكن قد تم" still reads as a negation.
        val body = smsBody.replace(DIRECTION_MARKS, "").replace(VOWEL_MARKS, "")
        if (NEGATED_PAST.containsMatchIn(body)) return null

        val base = ParsedTransaction(
            amount = BigDecimal.ZERO,
            type = TransactionType.EXPENSE,
            merchant = null,
            reference = null,
            accountLast4 = null,
            balance = null,
            smsBody = smsBody,
            sender = sender,
            timestamp = timestamp,
            bankName = getBankName(),
            currency = getCurrency()
        )
        return parseAccountNotice(body, base) ?: parseCardNotice(body, base)
    }

    private fun parseAccountNotice(body: String, base: ParsedTransaction): ParsedTransaction? {
        val isInstaPay = INSTAPAY.containsMatchIn(body)

        ACCOUNT_CREDIT.find(body)?.let { m ->
            return base.copy(
                amount = m.amount() ?: return null,
                currency = m.groups["cur"]!!.value,
                type = TransactionType.INCOME,
                merchant = if (isInstaPay) "InstaPay Transfer" else "Account Credit",
                accountLast4 = m.last4("acct")
            )
        }

        CARD_PAYMENT_CANCELLED.find(body)?.let { m ->
            val account = m.last4("acct")
            return base.copy(
                amount = m.amount() ?: return null,
                currency = m.groups["cur"]!!.value,
                type = TransactionType.TRANSFER,
                merchant = "Card Payment Reversal",
                accountLast4 = account,
                toAccount = account
            )
        }

        ACCOUNT_DEBIT.find(body)?.let { m ->
            val amount = m.amount() ?: return null
            val currency = m.groups["cur"]!!.value
            val from = m.last4("acct")
            val iban = m.groups["iban"]?.value
            val to = m.last4("to")
            return when {
                // Own credit / prepaid card: money moves between the user's own products.
                m.groups["card"] != null -> base.copy(
                    amount = amount,
                    currency = currency,
                    type = TransactionType.TRANSFER,
                    merchant = "Credit Card Payment",
                    accountLast4 = from,
                    fromAccount = from
                )
                // A full IBAN names someone else's account.
                iban != null -> base.copy(
                    amount = amount,
                    currency = currency,
                    type = TransactionType.EXPENSE,
                    merchant = "Transfer to IBAN ****${iban.takeLast(4)}",
                    accountLast4 = from
                )
                // Two masked account numbers: a transfer between the user's own accounts.
                to != null -> base.copy(
                    amount = amount,
                    currency = currency,
                    type = TransactionType.TRANSFER,
                    merchant = "Account Transfer",
                    accountLast4 = from,
                    fromAccount = from,
                    toAccount = to
                )
                else -> base.copy(
                    amount = amount,
                    currency = currency,
                    type = TransactionType.EXPENSE,
                    merchant = if (isInstaPay) "InstaPay Transfer" else "Bank Transfer",
                    accountLast4 = from
                )
            }
        }
        return null
    }

    private fun parseCardNotice(body: String, base: ParsedTransaction): ParsedTransaction? {
        ARABIC_CREDIT_CARD_SPEND.find(body)?.let { m ->
            return cardTransaction(m, base, isCreditCard = true, type = TransactionType.CREDIT)
        }
        ARABIC_CREDIT_CARD_DEPOSIT.find(body)?.let { m ->
            return cardTransaction(m, base, isCreditCard = true, type = TransactionType.INCOME)
        }
        ENGLISH_CARD_SPEND.find(body)?.let { m ->
            val isCreditCard = m.groups["credit"] != null
            val type = if (isCreditCard) TransactionType.CREDIT else TransactionType.EXPENSE
            return cardTransaction(m, base, isCreditCard, type)
        }
        return null
    }

    private fun cardTransaction(
        m: MatchResult,
        base: ParsedTransaction,
        isCreditCard: Boolean,
        type: TransactionType
    ): ParsedTransaction? {
        val amount = m.amount() ?: return null
        val currency = m.groups["cur"]!!.value.uppercase()
        val available = m.groups["avail"]?.value?.replace(",", "")?.toBigDecimalOrNull()
        val availableCurrency = m.groups["acur"]?.value?.uppercase()
        // The available balance / limit is quoted in the account's own currency: a SAR spend
        // with "available now EGP ..." is booked on an EGP account. Without that figure, only a
        // credit card is known to settle in EGP; a debit card may draw on a USD/EUR account.
        val accountCurrency = when {
            availableCurrency != null -> availableCurrency.takeIf { it != currency }
            isCreditCard && currency != getCurrency() -> getCurrency()
            else -> null
        }
        val merchant = m.groups["m"]?.value
            ?.replace(ATM_TERMINAL, "")
            ?.trim()
            ?.ifEmpty { null }
        return base.copy(
            amount = amount,
            currency = currency,
            type = type,
            merchant = merchant,
            accountLast4 = m.last4("acct"),
            // A credit card reports its available limit; a debit card its account balance.
            balance = if (isCreditCard) null else available,
            creditLimit = if (isCreditCard) available else null,
            isFromCard = true,
            accountCurrency = accountCurrency
        )
    }

    private fun MatchResult.amount(): BigDecimal? =
        groups["amt"]?.value?.replace(",", "")?.toBigDecimalOrNull()

    private fun MatchResult.last4(name: String): String? =
        groups[name]?.value?.filter { it.isDigit() }?.takeLast(4)?.ifEmpty { null }

    private companion object {
        const val AMT = """(?<amt>[\d,]*\.?\d+)"""

        // "تم" must start a word, optionally with the conjunction "و" attached ("وتم خصم"):
        // "لم يتم خصم" ("was not debited") contains "تم" inside "يتم" and must not match,
        // nor when the "ي" carries a vowel mark (U+064B-U+0652).
        const val WORD_START = """(?<![ء-ي\u064B-\u0652])و?"""

        // "فى" / "في" ("in" / "on"), spelled both ways by the bank.
        const val FI = """ف[ىي]"""

        const val MASKED_ACCOUNT = """[Xx*]*\d+"""

        val SENDER_SEPARATORS = Regex("""[\s_-]+""")

        // "تم اضافة مبلغ 12752EGP الى حساب رقم xxx1645"
        val ACCOUNT_CREDIT = Regex(
            """${WORD_START}تمت?\s+[إا]ضافة\s+مبلغ\s+$AMT\s*(?<cur>[A-Z]{3})\s+[إا]لى\s+حساب\s+رقم\s+(?<acct>$MASKED_ACCOUNT)"""
        )

        // "تم تحويل مبلغ 6284EGP من حساب رقم xxx9511 [الى حساب رقم xxx8716 | الى حساب رقم EG.. | الى كارت ائتمان]"
        val ACCOUNT_DEBIT = Regex(
            """${WORD_START}تم\s+تحويل\s+مبلغ\s+$AMT\s*(?<cur>[A-Z]{3})\s+من\s+حساب\s+رقم\s+(?<acct>$MASKED_ACCOUNT)""" +
                """(?:\s+[إا]لى\s+(?:حساب\s+رقم\s+(?:(?<iban>[A-Z]{2}\d{2}[A-Z0-9]{8,30})|(?<to>$MASKED_ACCOUNT))|(?<card>كارت\s+ائتمان)))?"""
        )

        // "تم الغاء تحويل مبلغ 8618EGP من حساب رقم xxx8707 الى كارت ائتمان / مسبق الدفع"
        val CARD_PAYMENT_CANCELLED = Regex(
            """${WORD_START}تم\s+[إا]لغاء\s+تحويل\s+مبلغ\s+$AMT\s*(?<cur>[A-Z]{3})\s+من\s+حساب\s+رقم\s+(?<acct>$MASKED_ACCOUNT)\s+[إا]لى\s+كارت\s+ائتمان"""
        )

        // "بطاقة بنك مصر الائتمانية *****9863، تم خصم مبلغ EGP 2720 في <merchant> بتاريخ 12/08/2025، الرصيدالمتاحEGP 40869.11"
        val ARABIC_CREDIT_CARD_SPEND = Regex(
            """بطاقة\s+بنك\s+مصر\s+الائتمانية\s*(?<acct>$MASKED_ACCOUNT)[\s،,]*${WORD_START}تم\s+خصم\s+مبلغ\s+(?<cur>[A-Z]{3})\s*$AMT\s+$FI\s+(?<m>.+?)\s+بتاريخ\s+[\d/]+""" +
                """(?:[\s،,]*الرصيد\s*المتاح\s*(?<acur>[A-Z]{3})\s*(?<avail>[\d,]*\.?\d+))?"""
        )

        // "بطاقة بنك مصر الائتمانية ****8107 تم ايداع 91723 EGP فى BM-Online يوم 21/03/2025 متاح الان EGP 65225"
        val ARABIC_CREDIT_CARD_DEPOSIT = Regex(
            """بطاقة\s+بنك\s+مصر\s+الائتمانية\s*(?<acct>$MASKED_ACCOUNT)[\s،,]*${WORD_START}تم\s+[إا]يداع\s+$AMT\s*(?<cur>[A-Z]{3})\s+$FI\s+(?<m>.+?)\s+يوم\s+[\d/]+""" +
                """(?:\s+متاح\s+[اآ]لان\s+(?<acur>[A-Z]{3})\s*(?<avail>[\d,]*\.?\d+))?"""
        )

        // "Thank you for using BM [credit] card ****1071 now Debited by EGP 822.07 at <merchant> on 12/08 ,available now EGP 3313.93"
        val ENGLISH_CARD_SPEND = Regex(
            """using\s+BM\s+(?<credit>credit\s+)?card\s*(?<acct>$MASKED_ACCOUNT)\s+now\s+debited\s+by\s+(?<cur>[A-Z]{3})\s*$AMT\s+(?:at|on)\s+(?<m>.+?)\s+on\s+[\d/]+""" +
                """(?:\s*,\s*available\s+now\s+(?<acur>[A-Z]{3})\s*(?<avail>[\d,]*\.?\d+))?""",
            RegexOption.IGNORE_CASE
        )

        // "عن طريق التحويل اللحظي" ("via instant transfer", i.e. InstaPay).
        val INSTAPAY = Regex("""التحويل\s+اللحظي""")

        // ATM merchants carry a terminal number: "BM DOWNTOWN ATM-No 12345678".
        val ATM_TERMINAL = Regex("""\s*-\s*No\s*\d+\s*$""", RegexOption.IGNORE_CASE)

        // "لم يكن قد تم خصم" ("had not been debited"): "تم" starts a word here.
        val NEGATED_PAST = Regex("""لم\s+يكن\s+(?:قد\s+)?تم""")

        val DIRECTION_MARKS = Regex("[\u061C\u200E\u200F\u202A-\u202E\u2066-\u2069]")

        val VOWEL_MARKS = Regex("[\u064B-\u0652]")
    }
}
