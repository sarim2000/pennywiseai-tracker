package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedAvailableCredit
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for BSF - Banque Saudi Fransi (Saudi Arabia) SMS messages.
 *
 * Handles both Arabic transfer formats and English card/transfer/SADAD formats:
 *
 * Arabic Outgoing (debit):
 *   عملية حوالة مالية صادرة مقبولة
 *   خصمت من حساب ****0136
 *   إلى <RECIPIENT>
 *   آيبان ****8287
 *   القيمة SAR 505.00
 *   الرسوم SAR 0.58
 *
 * Arabic Incoming (credit):
 *   حوالة واردة
 *   مبلغ: 359.0 SAR
 *   من: <SENDER>
 *   آيبان: ****4318
 *
 * English PoS Purchase (credit on a credit card, else expense):
 *   PoS Purchase SAR 18.50
 *   Transaction Fees 0.00
 *    At MERCHANT
 *   Credit Card *9999 conducted via SAMSUNG Pay
 *   Outstanding Balance SAR 120.42
 *    Available Balance SAR 15879.58
 *
 * English Online Purchase (same) — two variants:
 *   Variant A:
 *     Online Purchase
 *     Amount: 42.00 SAR
 *     At: Merchant #183
 *     Credit Card VISA *9999
 *   Variant B:
 *     Online Purchase
 *     SAR 55.00
 *     At MERCHANT
 *     Credit Card *9999
 *
 * English Incoming Transfer (income):
 *   Incoming Transfer
 *   Amount: SAR 500.00
 *   To: ****0136
 *   From: SENDER NAME
 *   IBAN: ****4318
 *
 * English Reverse Transaction (income):
 *   Reverse Transaction By: *9999;
 *   Credit Card Amount: SAR 25.00
 *   At: Merchant Name
 *
 * English Refund (income):
 *   Transaction Refund Amount: SAR 1.00
 *   At: MERCHANT_NAME
 *   Card Number: 400000_9999
 *
 * English Credit Card Payment (not a transaction, the paying account's debit is;
 * see [com.pennywiseai.parser.core.CardPaymentReceipt]):
 *   Credit Card Payment
 *   SAR 1000.10
 *   Credit Card *9999
 *
 * English SADAD / SADAD/MOI Payment (expense):
 *   SADAD Payment
 *   From: *9999;Credit Card
 *   Amount: SAR 150.00
 *
 * Sender: BSF
 */
class BSFBankParser : BankParser() {

    override fun getBankName() = "Banque Saudi Fransi"

    override fun getCurrency() = "SAR"

    override fun canHandle(sender: String): Boolean {
        val normalized = sender.uppercase().replace(SENDER_SEPARATOR, "")
        if (normalized == "BSF" || normalized.contains("BSFR")) return true
        // DLT-style headers e.g. "AD-BSF-S", "VK-BSF-T"
        if (BSF_TOKEN.containsMatchIn(sender.uppercase())) return true
        // Arabic name for Banque Saudi Fransi (Al Bank Al Saudi Al Fransi)
        if (sender.contains("الفرنسي")) return true
        return false
    }

    // Every card message states what is left to spend, a refund too. With it the app knows the stated
    // balance is what the card owes; the base parser reads it for spends only.
    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        val parsed = super.parse(smsBody, sender, timestamp) ?: return null
        val available = extractAvailableLimit(smsBody)?.takeIf { parsed.isFromCard } ?: return parsed
        return parsed.copy(creditLimit = available, reportedAvailableCredit = ParsedAvailableCredit(available, getCurrency()))
    }

    override fun extractAmount(message: String): BigDecimal? {
        // 1. Arabic labelled amount: القيمة (value) or مبلغ (amount). Never الرسوم (fee).
        val arAmountLabel = """(?:القيمة|مبلغ)"""
        Regex(
            """$arAmountLabel\s*:?\s*SAR\s*([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        ).find(message)?.let { return parseSarAmount(it.groupValues[1]) }

        Regex(
            """$arAmountLabel\s*:?\s*([0-9,]+(?:\.\d{1,2})?)\s*SAR""",
            RegexOption.IGNORE_CASE
        ).find(message)?.let { return parseSarAmount(it.groupValues[1]) }

        // 2. English "PoS Purchase SAR 18.50"
        Regex(
            """PoS\s+Purchase\s+SAR\s*([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        ).find(message)?.let { return parseSarAmount(it.groupValues[1]) }

        // 3. English "Amount: SAR 25.00" or "Amount: 42.00 SAR" (Online, Incoming, Reverse, Refund, SADAD)
        Regex(
            """Amount\s*:?\s*SAR\s*([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        ).find(message)?.let { return parseSarAmount(it.groupValues[1]) }

        Regex(
            """Amount\s*:?\s*([0-9,]+(?:\.\d{1,2})?)\s*SAR""",
            RegexOption.IGNORE_CASE
        ).find(message)?.let { return parseSarAmount(it.groupValues[1]) }

        // 4. English bare SAR amount line (Online Purchase variant B & Credit Card Payment)
        Regex(
            """(?:Online\s+Purchase|Credit\s+Card\s+Payment)\s*\n\s*SAR\s*([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        ).find(message)?.let { return parseSarAmount(it.groupValues[1]) }

        return null
    }

    private fun parseSarAmount(raw: String): BigDecimal? {
        val cleaned = raw.replace(",", "")
        return try {
            BigDecimal(cleaned)
        } catch (e: NumberFormatException) {
            null
        }
    }

    override fun extractTransactionType(message: String): TransactionType? {
        return when {
            // The English title decides first: a name can hold an Arabic keyword.
            ENGLISH_INCOME.containsMatchIn(message) -> TransactionType.INCOME
            ENGLISH_EXPENSE.containsMatchIn(message) ->
                if (CARD.containsMatchIn(message)) TransactionType.CREDIT else TransactionType.EXPENSE
            // Arabic
            message.contains("واردة") -> TransactionType.INCOME
            message.contains("صادرة") -> TransactionType.EXPENSE
            message.contains("خصم") -> TransactionType.EXPENSE
            else -> null
        }
    }

    override fun extractMerchant(message: String, sender: String): String? {
        // Arabic outgoing / incoming
        if (message.contains("صادرة")) {
            Regex("""إلى\s*:?\s*([^\n]+?)(?:\n|$)""").find(message)?.let { match ->
                cleanCounterparty(match.groupValues[1])?.let { return it }
            }
        }
        if (message.contains("واردة")) {
            Regex("""من\s*:?\s*([^\n]+?)(?:\n|$)""").find(message)?.let { match ->
                cleanCounterparty(match.groupValues[1])?.let { return it }
            }
        }

        // English Incoming Transfer: "From: SENDER NAME"
        if (message.contains("Incoming Transfer", ignoreCase = true)) {
            Regex("""From\s*:\s*([^\n]+?)(?:\n|$)""", RegexOption.IGNORE_CASE).find(message)?.let { match ->
                cleanCounterparty(match.groupValues[1])?.let { return it }
            }
        }

        // English PoS / Online / Reverse / Refund: "At: MERCHANT" or " At MERCHANT"
        // Scoped to avoid matching trailing "At: <date>" timestamps on Incoming Transfer messages.
        if (message.contains("Purchase", ignoreCase = true) ||
            message.contains("Reverse Transaction", ignoreCase = true) ||
            message.contains("Transaction Refund", ignoreCase = true)
        ) {
            Regex("""^\s*At\s*:?\s*([^\n]+?)(?:\n|$)""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
                .find(message)?.let { match ->
                    cleanCounterparty(match.groupValues[1])?.let { return it }
                }
        }

        if (message.contains("SADAD/MOI Payment", ignoreCase = true)) return "SADAD/MOI Payment"
        if (message.contains("SADAD Payment", ignoreCase = true)) return "SADAD Payment"

        return null
    }

    private fun cleanCounterparty(raw: String): String? {
        val value = raw.trim().trimEnd('*', '×', ' ', '\t')
        if (value.isBlank()) return null
        if (value.all { it == '*' || it == '×' || it.isDigit() || it.isWhitespace() }) return null
        val cleaned = cleanMerchantName(value)
        return if (isValidMerchantName(cleaned)) cleaned else null
    }

    override fun extractAccountLast4(message: String): String? {
        // Arabic: "خصمت من حساب ****0136"
        Regex("""حساب\s*\*+\s*(\d{3,4})""").find(message)?.let {
            return extractLast4Digits(it.groupValues[1])
        }
        // English: "Card Number: 400000_9999"
        Regex("""Card\s+Number\s*:\s*\d+_(\d{3,4})""", RegexOption.IGNORE_CASE).find(message)?.let {
            return extractLast4Digits(it.groupValues[1])
        }
        // English incoming transfer: "To: ****0136" is the user's own account.
        if (INCOMING_TRANSFER.containsMatchIn(message)) {
            return Regex("""^\s*To\s*:\s*\*+(\d{3,4})\s*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
                .find(message)?.let { extractLast4Digits(it.groupValues[1]) }
        }
        // English: "Credit Card *9999" / "Credit Card VISA *9999" / "By: *9999;" / "From: *9999;"
        Regex("""(?:Credit\s+Card(?:\s+[A-Z]+)?|By:|From:)\s*\*+(\d{3,4})""", RegexOption.IGNORE_CASE)
            .find(message)?.let {
                return extractLast4Digits(it.groupValues[1])
            }
        return null
    }

    override fun extractReference(message: String): String? {
        // Arabic: "آيبان ****8287" / "آيبان: ****4318"
        Regex("""آيبان\s*:?\s*([\*A-Z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(message)?.let {
                val value = it.groupValues[1].trim()
                if (value.isNotBlank()) return value
            }
        // English: "IBAN: ****4318"
        Regex("""IBAN\s*:?\s*([\*A-Z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(message)?.let {
                val value = it.groupValues[1].trim()
                if (value.isNotBlank()) return value
            }
        return null
    }

    // The English card messages also name the account the card belongs to, which the base check reads as "not a card".
    override fun detectIsCard(message: String): Boolean =
        CARD.containsMatchIn(message) || super.detectIsCard(message)

    // What a card owes and what is left to spend each have their own labels; the two add up to the card's limit.
    // A card message's plain "Balance" says neither, so it isn't saved.
    override fun extractBalance(message: String): BigDecimal? = when {
        CARD.containsMatchIn(message) -> CARD_OWED.find(message)?.let { parseSarAmount(it.groupValues[1]) }
        else -> super.extractBalance(message)
    }

    override fun extractAvailableLimit(message: String): BigDecimal? =
        CARD_AVAILABLE.find(message)?.let { parseSarAmount(it.groupValues[1]) }

    override fun isTransactionMessage(message: String): Boolean {
        if (SaudiTransactionMessageGuards.isDeclinedOrFailed(message)) return false
        if (message.contains("رمز") ||
            message.contains("كلمة المرور") ||
            message.contains("Statement Issued", ignoreCase = true) ||
            message.contains("Apple Wallet", ignoreCase = true) ||
            (message.contains("Apple Pay", ignoreCase = true) && message.contains("activate", ignoreCase = true)) ||
            message.contains("reported as", ignoreCase = true) ||
            message.contains("Credit Card Request", ignoreCase = true) ||
            message.contains("PENDING ISSUANCE", ignoreCase = true) ||
            message.contains("Status: Active", ignoreCase = true)
        ) {
            return false
        }
        return ENGLISH_INCOME.containsMatchIn(message) || ENGLISH_EXPENSE.containsMatchIn(message) ||
            listOf("حوالة", "واردة", "صادرة", "خصم").any { message.contains(it) }
    }

    private companion object {
        // The message starts with its title, so a shop or a note that holds the same words doesn't match.
        // A title with another word after it ("Online Purchase Reversal") is a different message.
        val ENGLISH_INCOME = Regex(
            """^\s*(?:Incoming\s+Transfer[ \t\r]*\n|Transaction\s+Refund\s+Amount\b""" +
                """|Reverse\s+Transaction\s+By\b)""",
            RegexOption.IGNORE_CASE
        )
        val ENGLISH_EXPENSE = Regex(
            """^\s*(?:PoS\s+Purchase\s+SAR\b|Online\s+Purchase[ \t\r]*\n|SADAD(?:/MOI)?\s+Payment[ \t\r]*\n)""",
            RegexOption.IGNORE_CASE
        )
        val INCOMING_TRANSFER = Regex("""^\s*Incoming\s+Transfer\b""", RegexOption.IGNORE_CASE)
        val CARD = Regex("""\bCredit\s+Card\b|\bCard\s+Number\b""", RegexOption.IGNORE_CASE)
        val CARD_OWED = Regex(
            """\b(?:Outstanding\s+Balance|Total\s+Amount\s+Due)\s*:?\s*SAR\s*([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        )
        val CARD_AVAILABLE = Regex(
            """\b(?:Available\s+Balance|Remaining\s+(?:Balance|Limit))\s*:?\s*SAR\s*([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        )
        val BSF_TOKEN = Regex("""(?:^|[^A-Z])BSF(?:[^A-Z]|$)""")
        val SENDER_SEPARATOR = Regex("[\\s\\-_]")
    }
}
