package com.pennywiseai.parser.core.email.impl

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.email.BaseEmailParser
import com.pennywiseai.parser.core.email.EmailParseResult
import com.pennywiseai.parser.core.email.EmailTextExtractor

/**
 * Parser for HDFC Bank transaction alert emails:
 * - Debit card spends (2 formats) and reversals
 * - UPI debits (VPA w/ merchant, VPA only, and account-to-account)
 * - UPI credits
 * - Auto-debit UMRN mandates
 * - Cheque clearing debits
 */
class HdfcEmailParser : BaseEmailParser() {

    private companion object {
        const val BANK_NAME = "HDFC Bank"

        val SENDER_FILTERS = listOf(
            "hdfcbank.bank.in",
            "hdfcbank.net",
            "hdfcbank.com",
            "hdfcbank"
        )

        val KNOWN_SUBJECT_KEYWORDS = listOf(
            "you have done a upi txn",
            "account update for your",
            "debited via debit card",
            "debited via credit card",
            "spent on your credit card",
            "transaction alert"
        )

        // 1. Debit / Credit Card spend format A:
        // "Rs.106.00 is debited from your ... Debit Card ending 0987 at MERCHANT on 15 Jun, 2021 at 05:03:24."
        val DEBIT_CARD_FORMAT_A = Regex(
            """(?:Rs\.?\s*(?:INR)?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)\s+is\s+(?:debited|spent|charged)\s+(?:from|on)\s+your\s+.+?(Debit|Credit)\s+Card\s+ending\s+(\d{4})\s+at\s+(.+?)\s+on\s+(\d{1,2})\s+([A-Za-z]{3}),?\s*(\d{4})\s+at\s+(\d{2}):(\d{2}):(\d{2})""",
            RegexOption.IGNORE_CASE
        )

        // 2. Debit / Credit Card spend format B:
        // "Thank you for using ... Debit Card ending with 0987 for Rs. 173.00 at AMAZON GIFT CARD on 14-07-2020 00:50:18."
        val DEBIT_CARD_FORMAT_B = Regex(
            """Thank\s+you\s+for\s+using\s+.+?(Debit|Credit)\s+Card\s+ending\s+(?:with\s+)?(\d{4})\s+for\s+(?:Rs\.?\s*(?:INR)?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)\s+at\s+(.+?)\s+on\s+(\d{2})-(\d{2})-(\d{4})\s+(\d{2}):(\d{2}):(\d{2})""",
            RegexOption.IGNORE_CASE
        )

        // 3. Debit / Credit Card reversal / refund:
        // "We note that a transaction for Rs 97.80, on your ... Debit Card ending 0987 at NEXTRA SIFI on 20-01-2026 01:40:41 is reversed."
        val DEBIT_CARD_REVERSAL = Regex(
            """transaction\s+for\s+(?:Rs\.?\s*(?:INR)?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)\s*,?\s*on\s+your\s+.+?(?:Debit|Credit)\s+Card\s+ending\s+(?:with\s+)?(\d{4})\s+at\s+(.+?)\s+on\s+(\d{2})-(\d{2})-(\d{4})\s+(\d{2}):(\d{2}):(\d{2})\s+is\s+reversed""",
            RegexOption.IGNORE_CASE
        )

        // 4a. UPI Debit (VPA + optional parenthesized merchant):
        // "Rs.96.00 is debited from your account ending 7890 towards VPA ...@ptybl (Sodexo MacD) on 03-12-23. UPI transaction reference no.: 1873434109474."
        // "Rs.10.00 has been debited from account **7890 to VPA yourme.electricity@icici on 10-06-23. Your UPI transaction reference number is 554544545445."
        val UPI_DEBIT_VPA = Regex(
            """(?:Rs\.?\s*(?:INR)?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)\s+(?:is|has\s+been)\s+debited\s+from\s+(?:your\s+)?account\s+(?:ending\s+)?\*{0,2}(\d{4})\s+(?:towards|to)\s+VPA\s+([^\s(]+?)(?:\s*\(([^)]+)\))?\s+on\s+(\d{2})-(\d{2})-(\d{2,4})""",
            RegexOption.IGNORE_CASE
        )

        // 4b. UPI Debit (Account-to-Account):
        // "Rs.20000.00 has been debited from account **7890 to account **2330 on 22-04-23.Your UPI transaction reference number is 669696976545."
        val UPI_DEBIT_ACCOUNT = Regex(
            """(?:Rs\.?\s*(?:INR)?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)\s+(?:is|has\s+been)\s+debited\s+from\s+(?:your\s+)?account\s+(?:ending\s+)?\*{0,2}(\d{4})\s+(?:towards|to)\s+account\s+\*{0,2}(\d{4})\s+on\s+(\d{2})-(\d{2})-(\d{2,4})""",
            RegexOption.IGNORE_CASE
        )

        val UPI_REF_REGEX = Regex(
            """UPI\s+(?:transaction\s+)?reference\s+(?:no\.?|number)\s*(?:is|:)\s*([A-Za-z0-9]+)""",
            RegexOption.IGNORE_CASE
        )

        // 5. UPI Credit:
        // "Rs.40.00 has been successfully credited to your ... account ending in 7890."
        // "a. Date: 18-11-20 b. Sender: NNAO KOL (VPA: *********9187@okicici) c. UPI Reference No.: 786288766786"
        val UPI_CREDIT_AMOUNT_AND_ACCOUNT = Regex(
            """(?:Rs\.?\s*(?:INR)?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)\s+has\s+been\s+(?:successfully\s+)?credited\s+to\s+your\s+.+?account\s+ending\s+(?:in\s+)?\*{0,2}(\d{4})""",
            RegexOption.IGNORE_CASE
        )
        val UPI_CREDIT_DATE = Regex("""Date\s*:\s*(\d{2})-(\d{2})-(\d{2,4})""", RegexOption.IGNORE_CASE)
        val UPI_CREDIT_SENDER = Regex(
            """Sender\s*:\s*(.+?)\s*(?:\(\s*VPA\s*:\s*([^)]+)\))?(?:\s+c\.|\s*UPI\s+Reference|$)""",
            RegexOption.IGNORE_CASE
        )

        // 6. Auto-Debit / UMRN Mandate:
        // "Rs.3000.00 has been debited from ... Account Number XXXXXXXXXX7890 towards DAS SAD LTD/NFB1234567 with UMRN ABCXYZ... on 16-Nov-2026."
        val UMRN_MANDATE_DEBIT = Regex(
            """(?:Rs\.?\s*(?:INR)?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)\s+has\s+been\s+debited\s+from\s+.+?Account\s+Number\s+[A-Z0-9*]*?(\d{4})\s+towards\s+(.+?)\s+with\s+UMRN\s+([A-Za-z0-9]+)\s+on\s+(\d{1,2})-([A-Za-z]{3})-(\d{4})""",
            RegexOption.IGNORE_CASE
        )

        // 7. Cheque cleared:
        // "cheque no. 000000000000 has been successfully cleared, and an amount of Rs. INR 3,529.00 has been deducted from your account ending XX7890"
        val CHEQUE_CLEARED = Regex(
            """cheque\s+no\.?\s*([A-Za-z0-9]+)\s+has\s+been\s+(?:successfully\s+)?cleared.*?amount\s+of\s+(?:Rs\.?\s*(?:INR)?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)\s+has\s+been\s+(?:deducted|debited)\s+from\s+(?:your\s+)?account\s+(?:ending\s+)?(?:XX|\*{0,2})(\d{4})""",
            RegexOption.IGNORE_CASE
        )
    }

    override fun getBankName(): String = BANK_NAME

    override fun getSupportedSenderFilters(): List<String> = SENDER_FILTERS

    override fun getSupportedAlertTypes(): List<String> = listOf(
        "Debit & Credit card spends and reversals",
        "UPI debits & credits (VPA and account transfers)",
        "Auto-debit UMRN mandates",
        "Cheque clearing alerts"
    )

    override fun canHandle(sender: String, subject: String): Boolean {
        val normSender = EmailTextExtractor.decodeRfc2047(sender).trim().lowercase()
        val normSubject = EmailTextExtractor.decodeRfc2047(subject).trim().lowercase()

        if (normSender.isNotEmpty()) {
            return SENDER_FILTERS.any { normSender.contains(it) }
        }
        return KNOWN_SUBJECT_KEYWORDS.any { normSubject.contains(it) }
    }

    override fun parseDetailed(
        subject: String,
        body: String,
        sender: String,
        timestamp: Long
    ): EmailParseResult {
        val extracted = EmailTextExtractor.extract(
            rawInput = body,
            fallbackSender = sender,
            fallbackSubject = subject,
            fallbackTimestamp = timestamp
        )
        val text = extracted.plainText
        if (text.isBlank()) {
            return EmailParseResult(null, BANK_NAME, text, usedBodyDateOnly = false)
        }
        val flatText = text.replace('\n', ' ')
        if (isNonTransactionMessage(extracted.subject, flatText)) {
            return EmailParseResult(null, BANK_NAME, text, usedBodyDateOnly = false)
        }
        val effectiveSender = extracted.sender.ifBlank { sender }.ifBlank { "alerts@hdfcbank.bank.in" }
        val effectiveFallbackTs = extracted.receivedAtMillis
        val dateOnlyIfNoArrival = effectiveFallbackTs <= 0L

        parseDebitCardFormatA(flatText, text, extracted.subject, effectiveSender, effectiveFallbackTs)?.let { tx ->
            return EmailParseResult(tx, BANK_NAME, text, usedBodyDateOnly = false)
        }
        parseDebitCardFormatB(flatText, text, extracted.subject, effectiveSender, effectiveFallbackTs)?.let { tx ->
            return EmailParseResult(tx, BANK_NAME, text, usedBodyDateOnly = false)
        }
        parseDebitCardReversal(flatText, text, effectiveSender, effectiveFallbackTs)?.let { tx ->
            return EmailParseResult(tx, BANK_NAME, text, usedBodyDateOnly = false)
        }
        parseUpiDebitVpa(flatText, text, extracted.subject, effectiveSender, effectiveFallbackTs)?.let { tx ->
            return EmailParseResult(tx, BANK_NAME, text, usedBodyDateOnly = dateOnlyIfNoArrival)
        }
        parseUpiDebitAccount(flatText, text, extracted.subject, effectiveSender, effectiveFallbackTs)?.let { tx ->
            return EmailParseResult(tx, BANK_NAME, text, usedBodyDateOnly = dateOnlyIfNoArrival)
        }
        parseUpiCredit(flatText, text, effectiveSender, effectiveFallbackTs)?.let { tx ->
            return EmailParseResult(tx, BANK_NAME, text, usedBodyDateOnly = dateOnlyIfNoArrival)
        }
        parseUmrnMandate(flatText, text, extracted.subject, effectiveSender, effectiveFallbackTs)?.let { tx ->
            return EmailParseResult(tx, BANK_NAME, text, usedBodyDateOnly = dateOnlyIfNoArrival)
        }
        parseChequeCleared(flatText, text, extracted.subject, effectiveSender, effectiveFallbackTs)?.let { tx ->
            return EmailParseResult(tx, BANK_NAME, text, usedBodyDateOnly = dateOnlyIfNoArrival)
        }

        return EmailParseResult(null, BANK_NAME, text, usedBodyDateOnly = false)
    }

    private fun resolveCardSpendType(
        cardKind: String,
        subject: String,
        flatText: String,
        rawMerchant: String
    ): TransactionType = when {
        isInvestmentTransaction(subject, flatText, rawMerchant) -> TransactionType.INVESTMENT
        cardKind.equals("credit", ignoreCase = true) -> TransactionType.CREDIT
        else -> TransactionType.EXPENSE
    }

    private fun parseDebitCardFormatA(
        flatText: String,
        normalizedBody: String,
        subject: String,
        sender: String,
        fallbackTs: Long
    ): ParsedTransaction? {
        val match = DEBIT_CARD_FORMAT_A.find(flatText) ?: return null
        val amount = parseAmount(match.groupValues[1]) ?: return null
        val cardKind = match.groupValues[2]
        val last4 = match.groupValues[3]
        val rawMerchant = match.groupValues[4]
        val merchant = cleanMerchant(rawMerchant).takeIf { isValidMerchantName(it) }
        val day = match.groupValues[5].toIntOrNull() ?: return null
        val month = parseMonthName(match.groupValues[6]) ?: return null
        val year = match.groupValues[7].toIntOrNull() ?: return null
        val hour = match.groupValues[8].toIntOrNull() ?: return null
        val minute = match.groupValues[9].toIntOrNull() ?: return null
        val second = match.groupValues[10].toIntOrNull() ?: return null
        val ts = parseBodyDateTime(day, month, year, hour, minute, second, arrivalTimestamp = fallbackTs) ?: return null

        val type = resolveCardSpendType(cardKind, subject, flatText, rawMerchant)

        return buildTransaction(
            amount = amount,
            type = type,
            merchant = merchant,
            reference = null,
            accountLast4 = last4,
            body = normalizedBody,
            flatText = flatText,
            sender = sender,
            timestamp = ts,
            isFromCard = true
        )
    }

    private fun parseDebitCardFormatB(
        flatText: String,
        normalizedBody: String,
        subject: String,
        sender: String,
        fallbackTs: Long
    ): ParsedTransaction? {
        val match = DEBIT_CARD_FORMAT_B.find(flatText) ?: return null
        val cardKind = match.groupValues[1]
        val last4 = match.groupValues[2]
        val amount = parseAmount(match.groupValues[3]) ?: return null
        val rawMerchant = match.groupValues[4]
        val merchant = cleanMerchant(rawMerchant).takeIf { isValidMerchantName(it) }
        val day = match.groupValues[5].toIntOrNull() ?: return null
        val month = match.groupValues[6].toIntOrNull() ?: return null
        val year = match.groupValues[7].toIntOrNull() ?: return null
        val hour = match.groupValues[8].toIntOrNull() ?: return null
        val minute = match.groupValues[9].toIntOrNull() ?: return null
        val second = match.groupValues[10].toIntOrNull() ?: return null
        val ts = parseBodyDateTime(day, month, year, hour, minute, second, arrivalTimestamp = fallbackTs) ?: return null

        val type = resolveCardSpendType(cardKind, subject, flatText, rawMerchant)

        return buildTransaction(
            amount = amount,
            type = type,
            merchant = merchant,
            reference = null,
            accountLast4 = last4,
            body = normalizedBody,
            flatText = flatText,
            sender = sender,
            timestamp = ts,
            isFromCard = true
        )
    }

    private fun parseDebitCardReversal(
        flatText: String,
        normalizedBody: String,
        sender: String,
        fallbackTs: Long
    ): ParsedTransaction? {
        val match = DEBIT_CARD_REVERSAL.find(flatText) ?: return null
        val amount = parseAmount(match.groupValues[1]) ?: return null
        val last4 = match.groupValues[2]
        val merchant = cleanMerchant(match.groupValues[3]).takeIf { isValidMerchantName(it) }
        val day = match.groupValues[4].toIntOrNull() ?: return null
        val month = match.groupValues[5].toIntOrNull() ?: return null
        val year = match.groupValues[6].toIntOrNull() ?: return null
        val hour = match.groupValues[7].toIntOrNull() ?: return null
        val minute = match.groupValues[8].toIntOrNull() ?: return null
        val second = match.groupValues[9].toIntOrNull() ?: return null
        val ts = parseBodyDateTime(day, month, year, hour, minute, second, arrivalTimestamp = fallbackTs) ?: return null

        return buildTransaction(
            amount = amount,
            type = TransactionType.INCOME,
            merchant = merchant,
            reference = null,
            accountLast4 = last4,
            body = normalizedBody,
            flatText = flatText,
            sender = sender,
            timestamp = ts,
            isFromCard = true
        )
    }

    private fun parseUpiDebitVpa(
        flatText: String,
        normalizedBody: String,
        subject: String,
        sender: String,
        fallbackTs: Long
    ): ParsedTransaction? {
        val match = UPI_DEBIT_VPA.find(flatText) ?: return null
        val amount = parseAmount(match.groupValues[1]) ?: return null
        val last4 = match.groupValues[2]
        val rawVpa = match.groupValues[3]
        val rawDisplayMerchant = match.groupValues[4]
        val vpa = cleanMerchant(rawVpa)
        val displayMerchant = cleanMerchant(rawDisplayMerchant).takeIf { isValidMerchantName(it) }.orEmpty()
        val day = match.groupValues[5].toIntOrNull() ?: return null
        val month = match.groupValues[6].toIntOrNull() ?: return null
        val year = match.groupValues[7].toIntOrNull() ?: return null
        val ts = parseBodyDateOnly(day, month, year, fallbackTs) ?: fallbackTs
        val reference = UPI_REF_REGEX.find(flatText)?.groupValues?.getOrNull(1)?.trim()

        val type = if (isInvestmentTransaction(subject, flatText, rawVpa, rawDisplayMerchant)) {
            TransactionType.INVESTMENT
        } else {
            TransactionType.EXPENSE
        }

        return buildTransaction(
            amount = amount,
            type = type,
            merchant = displayMerchant.ifBlank { vpa },
            reference = reference,
            accountLast4 = last4,
            body = normalizedBody,
            flatText = flatText,
            sender = sender,
            timestamp = ts,
            isFromCard = false
        )
    }

    private fun parseUpiDebitAccount(
        flatText: String,
        normalizedBody: String,
        subject: String,
        sender: String,
        fallbackTs: Long
    ): ParsedTransaction? {
        val match = UPI_DEBIT_ACCOUNT.find(flatText) ?: return null
        val amount = parseAmount(match.groupValues[1]) ?: return null
        val fromLast4 = match.groupValues[2]
        val toLast4 = match.groupValues[3]
        val day = match.groupValues[4].toIntOrNull() ?: return null
        val month = match.groupValues[5].toIntOrNull() ?: return null
        val year = match.groupValues[6].toIntOrNull() ?: return null
        val ts = parseBodyDateOnly(day, month, year, fallbackTs) ?: fallbackTs
        val reference = UPI_REF_REGEX.find(flatText)?.groupValues?.getOrNull(1)?.trim()
        val type = if (isInvestmentTransaction(subject, flatText)) {
            TransactionType.INVESTMENT
        } else {
            TransactionType.EXPENSE
        }

        return buildTransaction(
            amount = amount,
            type = type,
            merchant = "Account **$toLast4",
            reference = reference,
            accountLast4 = fromLast4,
            fromAccount = fromLast4,
            toAccount = toLast4,
            body = normalizedBody,
            flatText = flatText,
            sender = sender,
            timestamp = ts,
            isFromCard = false
        )
    }

    private fun parseUpiCredit(
        flatText: String,
        normalizedBody: String,
        sender: String,
        fallbackTs: Long
    ): ParsedTransaction? {
        val mainMatch = UPI_CREDIT_AMOUNT_AND_ACCOUNT.find(flatText) ?: return null
        val amount = parseAmount(mainMatch.groupValues[1]) ?: return null
        val last4 = mainMatch.groupValues[2]

        val ts = UPI_CREDIT_DATE.find(flatText)?.let { dm ->
            val d = dm.groupValues[1].toIntOrNull()
            val m = dm.groupValues[2].toIntOrNull()
            val y = dm.groupValues[3].toIntOrNull()
            if (d != null && m != null && y != null) parseBodyDateOnly(d, m, y, fallbackTs) else null
        } ?: fallbackTs

        val senderMatch = UPI_CREDIT_SENDER.find(flatText)
        val senderName = cleanMerchant(senderMatch?.groupValues?.getOrNull(1).orEmpty())
            .takeIf { isValidMerchantName(it) }
            .orEmpty()
        val vpa = cleanMerchant(senderMatch?.groupValues?.getOrNull(2).orEmpty())
        val reference = UPI_REF_REGEX.find(flatText)?.groupValues?.getOrNull(1)?.trim()

        return buildTransaction(
            amount = amount,
            type = TransactionType.INCOME,
            merchant = senderName.ifBlank { vpa.ifBlank { "UPI Credit" } },
            reference = reference,
            accountLast4 = last4,
            body = normalizedBody,
            flatText = flatText,
            sender = sender,
            timestamp = ts,
            isFromCard = false
        )
    }

    private fun parseUmrnMandate(
        flatText: String,
        normalizedBody: String,
        subject: String,
        sender: String,
        fallbackTs: Long
    ): ParsedTransaction? {
        val match = UMRN_MANDATE_DEBIT.find(flatText) ?: return null
        val amount = parseAmount(match.groupValues[1]) ?: return null
        val last4 = match.groupValues[2]
        val rawMerchant = match.groupValues[3]
        val merchant = cleanMerchant(rawMerchant).ifBlank { rawMerchant.trim() }
        val umrn = match.groupValues[4].trim()
        val day = match.groupValues[5].toIntOrNull() ?: return null
        val month = parseMonthName(match.groupValues[6]) ?: return null
        val year = match.groupValues[7].toIntOrNull() ?: return null
        val ts = parseBodyDateOnly(day, month, year, fallbackTs) ?: fallbackTs

        val type = if (isInvestmentTransaction(subject, flatText, rawMerchant)) {
            TransactionType.INVESTMENT
        } else {
            TransactionType.EXPENSE
        }

        return buildTransaction(
            amount = amount,
            type = type,
            merchant = merchant,
            reference = umrn,
            accountLast4 = last4,
            body = normalizedBody,
            flatText = flatText,
            sender = sender,
            timestamp = ts,
            isFromCard = false
        )
    }

    private fun parseChequeCleared(
        flatText: String,
        normalizedBody: String,
        subject: String,
        sender: String,
        fallbackTs: Long
    ): ParsedTransaction? {
        val match = CHEQUE_CLEARED.find(flatText) ?: return null
        val chequeNo = match.groupValues[1].trim()
        val amount = parseAmount(match.groupValues[2]) ?: return null
        val last4 = match.groupValues[3]

        val type = if (isInvestmentTransaction(subject, flatText)) {
            TransactionType.INVESTMENT
        } else {
            TransactionType.EXPENSE
        }

        return buildTransaction(
            amount = amount,
            type = type,
            merchant = "Cheque #$chequeNo",
            reference = chequeNo,
            accountLast4 = last4,
            body = normalizedBody,
            flatText = flatText,
            sender = sender,
            timestamp = fallbackTs,
            isFromCard = false
        )
    }

    private fun buildTransaction(
        amount: java.math.BigDecimal,
        type: TransactionType,
        merchant: String?,
        reference: String?,
        accountLast4: String?,
        body: String,
        flatText: String,
        sender: String,
        timestamp: Long,
        isFromCard: Boolean,
        fromAccount: String? = null,
        toAccount: String? = null
    ): ParsedTransaction {
        val balance = extractBalance(flatText)
        val creditLimit = if (type == TransactionType.CREDIT) extractAvailableLimit(flatText) else null
        val tx = ParsedTransaction(
            amount = amount,
            type = type,
            merchant = merchant?.takeIf { it.isNotBlank() },
            reference = reference?.takeIf { it.isNotBlank() },
            accountLast4 = accountLast4,
            balance = balance,
            creditLimit = creditLimit,
            smsBody = body,
            sender = sender,
            timestamp = timestamp,
            bankName = BANK_NAME,
            isFromCard = isFromCard,
            currency = "INR",
            fromAccount = fromAccount,
            toAccount = toAccount
        )
        return tx.copy(transactionHash = tx.generateTransactionId())
    }
}
