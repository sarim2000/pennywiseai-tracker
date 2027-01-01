package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.CompiledPatterns
import com.pennywiseai.parser.core.Constants
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Base class for bank-specific message parsers.
 * Each bank should extend this class and implement its specific parsing logic.
 */
abstract class BankParser {

    private companion object {
        /**
         * A credit-limit clause and its figure: "Avl Limit: INR 57888.3",
         * "Available Limit: INR 3,30,022.99", "Avl Lmt INR 35182.45". The limit is
         * never the transaction amount, so it's masked out before the amount
         * patterns run (#888).
         */
        val CREDIT_LIMIT_CLAUSE = Regex(
            """\b(?:Avl|Avail|Available)\.?\s+(?:Credit\s+)?(?:Limit|Lmt)\b\s*(?:is)?\s*:?\s*(?:INR|Rs\.?|₹)?\s*[0-9,]*\.?\d+""",
            RegexOption.IGNORE_CASE
        )

        /** A verb saying money actually moved — used to tell a payment from a reminder. */
        val COMPLETED_MONEY_VERB = Regex(
            """\b(debited|deducted|credited|deposited|withdrawn|spent|received|transferred|""" +
                """sent|charged|used|refunded|reversed|paid|purchased)\b"""
        )

        // National Stock Exchange as a whole word; plain "nse" also matches "finserv"/"expense".
        private val NSE_WORD = Regex("""\bnse\b""")
        // Short investment words that also sit inside names: "gossip", "ankit enterprises",
        // "hippo", "website". Whole words only (#1801).
        private val SHORT_INVESTMENT_WORD = Regex("""\b(?:sip|kite|ipo|bse|elss)\b""")
        /** ACH/NACH/ECS as a word, or glued to ICICI's "Info" ("InfoACH*…"). Lowercase input. */
        private val AUTO_PAY_RAIL = Regex("""(?:\b|info)(?:n?ach|ecs)\b""")

        /** A loan lender as the auto-pay payee (names are often truncated: "LICHousin"). */
        private val LOAN_PAYEE = Regex("""housin|home\s*loan|\bloans?\b|\bemi\b|financ""")

        /** Words that only a loan repayment uses; they beat an investment keyword ("Edelweiss"). */
        private val LOAN_REPAYMENT = Regex("""\bloans?\b|\bemi\b""")

        private val ONE_TIME_PASSWORD = Regex("""one[-\s]?time password""")
        private val OTP_WORD = Regex("""(?<![a-z])otps?(?![a-z])""")
        private val ASBA_WORD = Regex("""\basba\b""")

        /** Debit verbs that mark a convert-to-EMI SMS as a completed payment, not an offer. */
        private val EMI_DEBIT_VERB = Regex("""\b(debited|deducted|spent|charged|withdrawn)\b""")

        // "Convert Rs.3619 spent on your … Card … to SmartEMI": the "spent" names the
        // past purchase the offer is about, not a new debit.
        private val CONVERT_SPENT_OFFER = Regex("""\bconvert\s+(?:rs\.?|inr|₹)\s*[\d,]+(?:\.\d+)?\s+spent\b""")

        // "NEFT … for Rs. X has been credited to the beneficiary account": delivery
        // report for an outgoing transfer already booked from its debit SMS.
        private val CREDITED_TO_BENEFICIARY = Regex("""\bcredited\s+to\s+(?:the\s+)?beneficiary\b""")

        // No digit may come before it: a loan ad appended to a real transaction alert
        // follows that alert's own amount, and the alert must still parse.
        private val LOAN_AD = Regex("""^\D*\bloan\s+(?:of\s+)?up\s?to\s+(?:rs|inr|₹)""")

        // Within one sentence; the period of "A/c No." doesn't end it. "If your account is not debited …" is only a notice.
        private val ACCOUNT_NOT_DEBITED = Regex(
            """(?<!\bif )(?<!\bif your )(?<!\bif the )\b(?:account|acct|acc|a/c)\b(?:[^.]|(?<=\bno)\.)*?""" +
                """\b(?:is|was|has|could)\s+not\s+(?:been\s+|be\s+)?debited\b(?!\s+by\s+you\b)"""
        )
        private val MONEY_RETURNED = Regex("""\b(?:is|was|been)\s+(?:credited|refunded|reversed)\b""")
        private val MONEY_MOVED = Regex("""\b(?:debited|credited|refund(?:ed)?|reversed)\b""")

        private val CURRENCY_BEFORE_AMOUNT = Regex("""([A-Z]{3})\s*[0-9,]+(?:\.\d{2})?""", RegexOption.IGNORE_CASE)

        /** A masked card number: "XXXX1234", "*1234", "1234". */
        private val MASKED_CARD = Regex("""(?:xx|XX|\*{2,})?\d{4}""")

        // Currency token: most banks print "Rs"/"₹", but some (e.g. IndusInd) use
        // "Avl Lmt: INR ..." — accept all three.
        private const val LIMIT_CURRENCY = """(?:Rs\.?|INR|₹)"""
        private val AVAILABLE_LIMIT_PATTERNS = listOf(
            // "Available limit Rs.111,111.89" / "Available limit INR 111,111.89"
            Regex("""Available\s+limit\s+$LIMIT_CURRENCY\s*([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE),
            // "Available limit: Rs 111,111.89"
            Regex("""Available\s+limit:?\s*$LIMIT_CURRENCY\s*([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE),
            // "Avl Lmt: Rs 111,111.89" / "Avl Lmt: INR 111,111.89" (ICICI, IndusInd, others)
            Regex("""Avl\s+Lmt:?\s*$LIMIT_CURRENCY\s*([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE),
            // "Avail Limit Rs.111,111.89"
            Regex("""Avail\s+Limit:?\s*$LIMIT_CURRENCY\s*([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE),
            // "Available Credit Limit: Rs.111,111.89"
            Regex("""Available\s+Credit\s+Limit:?\s*$LIMIT_CURRENCY\s*([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE),
            // "Limit: Rs.111,111.89" (generic, but only for credit card messages)
            Regex("""(?:^|\s)Limit:?\s*$LIMIT_CURRENCY\s*([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
        )

        /** Words that are never a merchant name; "BLOCK …" instructions are caught by prefix. */
        private val MERCHANT_STOP_WORDS = setOf(
            "USING", "VIA", "THROUGH", "BY", "WITH", "FOR", "TO", "FROM", "AT", "THE", "BLOCK"
        )
    }

    /**
     * Returns the name of the bank this parser handles.
     */
    abstract fun getBankName(): String

    /**
     * Checks if this parser can handle messages from the given sender.
     */
    abstract fun canHandle(sender: String): Boolean

    /**
     * Returns the currency used by this bank.
     * Defaults to INR for Indian banks. International banks should override this.
     */
    open fun getCurrency(): String = "INR"

    /**
     * The currencies this bank's accounts are held in: one per market it serves. An
     * account stored in one of them is in its own currency; any other was taken from
     * a foreign-currency spend. Just [getCurrency] unless one parser covers several
     * markets.
     */
    open fun getAccountCurrencies(): Set<String> = setOf(getCurrency())

    /**
     * Parses an SMS message and extracts transaction information.
     * Returns null if the message cannot be parsed.
     */
    open fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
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

        // Extract available limit for credit card transactions
        val availableLimit = if (type == TransactionType.CREDIT) extractAvailableLimit(smsBody) else null

        val rawAccountLast4 = extractAccountLast4(smsBody)
        val safeAccountLast4 = rawAccountLast4?.let { extractLast4Digits(it) } ?: rawAccountLast4

        return ParsedTransaction(
            amount = amount,
            type = type,
            merchant = extractMerchant(smsBody, sender),
            reference = extractReference(smsBody),
            accountLast4 = safeAccountLast4,
            balance = extractBalance(smsBody),
            creditLimit = availableLimit,  // TODO: This is actually available limit, will be fixed in SmsReaderWorker
            smsBody = smsBody,
            sender = sender,
            timestamp = timestamp,
            bankName = getBankName(),
            isFromCard = detectIsCard(smsBody),
            currency = transactionCurrency(smsBody),
            isMobileWallet = isMobileWallet(),
            accountCurrency = accountCurrency(smsBody)
        )
    }

    /**
     * Currency of this message's amount. Defaults to the bank's home currency;
     * parsers whose cards post foreign-currency spends override it so the amount
     * isn't tagged with the wrong currency.
     */
    protected open fun transactionCurrency(message: String): String = getCurrency()

    /**
     * Currency the account's balance/limit is kept in, when it differs from
     * [transactionCurrency] — see [ParsedTransaction.accountCurrency]. Null by
     * default ("same as the transaction").
     */
    protected open fun accountCurrency(message: String): String? = null

    /**
     * Whether this parser represents a mobile-money wallet whose SMS carries a
     * running balance but no per-account number (e.g. eMola, M-Pesa Mozambique).
     * When true, the app derives a single service-level account row from the
     * balance instead of requiring an accountLast4. Defaults to false.
     */
    open fun isMobileWallet(): Boolean = false

    /**
     * Checks if the message is a transaction message (not OTP, promotional, etc.)
     */
    protected open fun isTransactionMessage(message: String): Boolean {
        if (isNonTransactionMessage(message)) return false

        // Must contain transaction keywords
        val transactionKeywords = listOf(
            "debited", "credited", "withdrawn", "deposited",
            "spent", "received", "transferred", "paid"
        )

        return message.lowercase().let { lower -> transactionKeywords.any { lower.contains(it) } }
    }

    /**
     * Messages that carry an amount but are never a transaction: OTPs, promos,
     * payment requests and due/reminder notices.
     *
     * Subclasses that need their own keyword list should call this instead of
     * re-listing these checks — copies drifted out of sync and let reminders
     * through as real spends.
     */
    protected fun isNonTransactionMessage(message: String): Boolean {
        val lowerMessage = message.lowercase()

        // Skip OTP messages
        if (OTP_WORD.containsMatchIn(lowerMessage) ||
            // Hyphenated "One-Time Password" (Amex SafeKey) used to slip through
            // and got booked as a card spend.
            lowerMessage.contains(ONE_TIME_PASSWORD) ||
            lowerMessage.contains("verification code")
        ) {
            return true
        }

        // Skip promotional messages
        if (lowerMessage.contains("offer") ||
            lowerMessage.contains("discount") ||
            lowerMessage.contains("cashback offer") ||
            lowerMessage.contains("win ") ||
            LOAN_AD.containsMatchIn(lowerMessage)
        ) {
            return true
        }

        // Skip auto-debits the bank dropped because the bill was settled another way:
        // "Auto debit of … not processed as bill already paid". The "paid" there is
        // the earlier payment, not this debit.
        if (lowerMessage.contains("not processed") &&
            lowerMessage.contains("already paid") &&
            !MONEY_MOVED.containsMatchIn(lowerMessage)
        ) {
            return true
        }

        // Skip failed debits: "Your account is not debited with Rs … for Autopay due to cbs
        // rejection" (#2028). Only about the account itself, and "was not debited by you" is a
        // fraud notice under a real debit. Money already returned in the same message is real.
        if (ACCOUNT_NOT_DEBITED.containsMatchIn(lowerMessage) && !MONEY_RETURNED.containsMatchIn(lowerMessage)) {
            return true
        }

        // Skip payment request messages (common across banks)
        if (lowerMessage.contains("has requested") ||
            lowerMessage.contains("payment request") ||
            lowerMessage.contains("collect request") ||
            lowerMessage.contains("requesting payment") ||
            lowerMessage.contains("requests rs") ||
            lowerMessage.contains("ignore if already paid")
        ) {
            return true
        }

        // Skip merchant payment acknowledgments
        if (lowerMessage.contains("have received payment")) {
            return true
        }

        // Skip IPO/ASBA fund blocking — the money is earmarked, not debited.
        // ("Your ASBA application ... value of Rs X is blocked in your ... account")
        if (ASBA_WORD.containsMatchIn(lowerMessage) ||
            lowerMessage.contains("is blocked in your")
        ) {
            return true
        }

        // Skip reward/gift voucher DELIVERY notices — no money moves in the
        // account. Deliberately narrow: buying a voucher is a real expense, so
        // anything carrying a debit verb still parses.
        if ((lowerMessage.contains("e-voucher") || lowerMessage.contains("evoucher")) &&
            (lowerMessage.contains("received") ||
                lowerMessage.contains("reward") ||
                lowerMessage.contains("redemption")) &&
            !lowerMessage.contains("spent") &&
            !lowerMessage.contains("debited") &&
            !lowerMessage.contains("charged")
        ) {
            return true
        }

        // Skip convert-your-bill-to-EMI offers: "You can convert your Credit Card
        // … outstanding bill of Rs.X into SmartEMI … SMS SMARTEMI YES" (#885).
        // Only the invitation — a completed EMI payment ("Rs.3282 debited …
        // towards SmartEMI") still parses. Debit verbs only: the offer itself says
        // "Ignore if any amount is already paid".
        if (lowerMessage.contains("convert") &&
            (lowerMessage.contains("smartemi") || lowerMessage.contains("into emi")) &&
            (!EMI_DEBIT_VERB.containsMatchIn(lowerMessage) || CONVERT_SPENT_OFFER.containsMatchIn(lowerMessage))
        ) {
            return true
        }

        if (CREDITED_TO_BENEFICIARY.containsMatchIn(lowerMessage)) {
            return true
        }

        // Skip future-debit intimations ("INR X for <merchant> will be auto-debited
        // ... by <date>", "For the upcoming UPI AutoPay Mandate … your account will
        // be debited with Rs.X"). These announce a future debit; the real debit
        // arrives as its own SMS, so booking them doubled the spend.
        if (lowerMessage.contains("will be auto-debited") ||
            lowerMessage.contains("will be auto debited") ||
            lowerMessage.contains("will be debited")
        ) {
            return true
        }

        // Bill-due reminders: "… bill of INR X due on 28-09-26. Pay on <link>".
        // A real payment can mention a due date too ("Sent Rs.X … for EMI due on
        // …"), so only skip when no completed-money verb is present. The list
        // covers every completed verb the parsers recognise; word boundaries so
        // the "paid" inside "Postpaid" doesn't count.
        if (lowerMessage.contains("due on") && !COMPLETED_MONEY_VERB.containsMatchIn(lowerMessage)) {
            return true
        }

        // Skip payment reminder/due messages
        if (lowerMessage.contains("is due") ||
            lowerMessage.contains("min amount due") ||
            lowerMessage.contains("minimum amount due") ||
            lowerMessage.contains("in arrears") ||
            lowerMessage.contains("is overdue") ||
            lowerMessage.contains("ignore if paid") ||
            (lowerMessage.contains("pls pay") && lowerMessage.contains("min of"))
        ) {
            return true
        }

        return false
    }

    /**
     * Extracts the transaction currency from the message.
     * Can be overridden by specific bank parsers for custom logic.
     */
    protected open fun extractCurrency(message: String): String? {
        // Default implementation - try to find currency pattern
        CURRENCY_BEFORE_AMOUNT.find(message)?.let { match ->
            return match.groupValues[1].uppercase()
        }
        return null
    }

    /**
     * Extracts the transaction amount from the message.
     */
    protected open fun extractAmount(message: String): BigDecimal? {
        val withoutLimit = CREDIT_LIMIT_CLAUSE.replace(message, " ")
        for (pattern in CompiledPatterns.Amount.ALL_PATTERNS) {
            pattern.find(withoutLimit)?.let { match ->
                val amountStr = match.groupValues[1].replace(",", "")
                return try {
                    BigDecimal(amountStr)
                } catch (e: NumberFormatException) {
                    null
                }
            }
        }

        return null
    }

    /**
     * Extracts the transaction type (INCOME/EXPENSE/INVESTMENT).
     */
    protected open fun extractTransactionType(message: String): TransactionType? {
        // "Not debited" beside a completed refund says nothing about which way the money went.
        val lowerMessage = ACCOUNT_NOT_DEBITED.replace(message.lowercase(), " ")

        // Check for investment transactions first (highest priority)
        if (isInvestmentTransaction(lowerMessage)) {
            return TransactionType.INVESTMENT
        }

        return when {
            lowerMessage.contains("debited") -> TransactionType.EXPENSE
            lowerMessage.contains("withdrawn") -> TransactionType.EXPENSE
            lowerMessage.contains("spent") -> TransactionType.EXPENSE
            lowerMessage.contains("charged") -> TransactionType.EXPENSE
            lowerMessage.contains("paid") -> TransactionType.EXPENSE
            lowerMessage.contains("purchase") -> TransactionType.EXPENSE
            lowerMessage.contains("deducted") -> TransactionType.EXPENSE

            lowerMessage.contains("credited") -> TransactionType.INCOME
            lowerMessage.contains("deposited") -> TransactionType.INCOME
            lowerMessage.contains("received") -> TransactionType.INCOME
            lowerMessage.contains("refund") -> TransactionType.INCOME
            lowerMessage.contains("cashback") && !lowerMessage.contains("earn cashback") -> TransactionType.INCOME

            else -> null
        }
    }

    /**
     * Checks if the message is for an investment transaction.
     * Can be overridden by specific bank parsers for custom logic.
     */
    protected open fun isInvestmentTransaction(lowerMessage: String): Boolean {
        // Edelweiss and similar names are both brokers and lenders; a loan EMI is a spend.
        if (LOAN_REPAYMENT.containsMatchIn(lowerMessage)) return false

        val investmentKeywords = listOf(
            // Clearing corporations
            "iccl",                         // Indian Clearing Corporation Limited
            "indian clearing corporation",
            "nsccl",                        // NSE Clearing Corporation
            "nse clearing",
            "clearing corporation",

            // Investment platforms
            "groww",
            "zerodha",
            "upstox",
            "kuvera",
            "paytm money",
            "etmoney",
            "coin by zerodha",
            "smallcase",
            "angel one",
            "angel broking",
            "5paisa",
            "icici securities",
            "icici direct",
            "hdfc securities",
            "kotak securities",
            "motilal oswal",
            "sharekhan",
            "edelweiss",
            "axis direct",
            "sbi securities",

            // Investment types
            "mutual fund",
            "folio",                        // Mutual fund folio
            "demat",
            "stockbroker",
            "digital gold",                 // Digital Gold investments
            "sovereign gold",               // Sovereign Gold Bonds

            // Stock exchanges
            "cdsl",                         // Central Depository Services
            "nsdl"                          // National Securities Depository
        )

        if (NSE_WORD.containsMatchIn(lowerMessage)) return true
        // SIP, Kite, IPO, BSE, ELSS
        if (SHORT_INVESTMENT_WORD.containsMatchIn(lowerMessage)) return true
        if (investmentKeywords.any { lowerMessage.contains(it) }) return true

        // Auto-pay rails (excluding mandate/UMRN to avoid subscription false
        // positives): an ACH/NACH/ECS debit is usually a SIP, but a loan EMI to a
        // lender ("ACH*LICHousin", "NACH*BAJAJ FINANCE") is a spend, not an
        // investment. Whole words, so "each"/"reach" don't count as ACH.
        return AUTO_PAY_RAIL.containsMatchIn(lowerMessage) && !LOAN_PAYEE.containsMatchIn(lowerMessage)
    }

    /**
     * Extracts merchant/payee information.
     */
    protected open fun extractMerchant(message: String, sender: String): String? {
        for (pattern in CompiledPatterns.Merchant.ALL_PATTERNS) {
            pattern.find(message)?.let { match ->
                val merchant = cleanMerchantName(match.groupValues[1].trim())
                if (isValidMerchantName(merchant)) {
                    return merchant
                }
            }
        }

        return null
    }

    /**
     * Extracts transaction reference number.
     */
    protected open fun extractReference(message: String): String? {
        for (pattern in CompiledPatterns.Reference.ALL_PATTERNS) {
            pattern.find(message)?.let { match ->
                return match.groupValues[1].trim()
            }
        }

        return null
    }

    /**
     * Extracts last 4 digits from a raw captured string.
     * Filters to digits only, takes last 4. Returns null if fewer than 3 digits.
     */
    protected fun extractLast4Digits(raw: String): String? {
        val digits = raw.filter { it.isDigit() }
        val last4 = digits.takeLast(4)
        return if (last4.length >= 3) last4 else null
    }

    /**
     * Extracts last 4 digits of account number.
     */
    protected open fun extractAccountLast4(message: String): String? {
        for (pattern in CompiledPatterns.Account.ALL_PATTERNS) {
            pattern.find(message)?.let { match ->
                val rawCapture = match.groupValues[1]
                val last4 = extractLast4Digits(rawCapture)

                if (last4 != null && isValidAccountLast4(last4, match.value, message)) {
                    return last4
                }
            }
        }

        return null
    }

    /**
     * Validates that the extracted 4 digits are actually part of an account number,
     * not a date, RRN, or other numeric field.
     */
    private fun isValidAccountLast4(last4: String, matchedText: String, fullMessage: String): Boolean {
        // Escape the last4 for safe regex usage
        val escapedLast4 = Regex.escape(last4)

        // Check if it's part of a date pattern (dd/mm/yyyy, dd-mm-yyyy, etc.). Unanchored,
        // so these also cover "on 04/11/2025" and "dated 05-02-2025".
        val datePatterns = listOf(
            Regex("""\d{1,2}[/-]\d{1,2}[/-]$escapedLast4"""),  // 04/11/2025, 05-02-2025
            Regex("""$escapedLast4[/-]\d{1,2}[/-]\d{1,2}""")  // 2025/11/04, 2025-02-05
        )

        for (datePattern in datePatterns) {
            if (datePattern.find(fullMessage) != null) {
                return false
            }
        }

        // Check if it's a standalone year (2024, 2025, etc.)
        if (last4.toIntOrNull() in 2000..2099) {
            // Only reject if it appears to be a year in date context
            val yearContextPatterns = listOf(
                Regex("""\bdated\s+.*?$escapedLast4""", RegexOption.IGNORE_CASE),
                Regex("""$escapedLast4(?:\s|$)""")  // Year at end of phrase
            )

            for (yearPattern in yearContextPatterns) {
                if (yearPattern.find(fullMessage) != null) {
                    // Only reject if NOT preceded by "Account" or "A/c" within 25 chars
                    val accountBeforeYear = Regex("""(?:A/c|Account|Acct).{0,25}$escapedLast4""", RegexOption.IGNORE_CASE)
                    if (accountBeforeYear.find(fullMessage) == null) {
                        return false
                    }
                }
            }
        }

        return true
    }

    /**
     * Extracts balance after transaction.
     */
    protected open fun extractBalance(message: String): BigDecimal? {
        for (pattern in CompiledPatterns.Balance.ALL_PATTERNS) {
            pattern.find(message)?.let { match ->
                val balanceStr = match.groupValues[1].replace(",", "")
                return try {
                    BigDecimal(balanceStr)
                } catch (e: NumberFormatException) {
                    null
                }
            }
        }

        return null
    }

    /**
     * Extracts credit card available limit from the message.
     * This is the remaining credit available to spend, NOT the total credit limit.
     */
    protected open fun extractAvailableLimit(message: String): BigDecimal? {
        // Only ever evaluated for CREDIT messages (extractAvailableLimit is gated on
        // type == CREDIT in parse()).
        for (pattern in AVAILABLE_LIMIT_PATTERNS) {
            pattern.find(message)?.let { match ->
                val limitStr = match.groupValues[1].replace(",", "")
                return try {
                    BigDecimal(limitStr)
                } catch (e: NumberFormatException) {
                    null
                }
            }
        }

        return null
    }

    /**
     * Detects if the transaction is from a card (credit/debit) based on message patterns.
     * First excludes account-related patterns, then checks for actual card patterns.
     */
    protected open fun detectIsCard(message: String): Boolean {
        val lowerMessage = message.lowercase()

        // FIRST: Explicitly exclude account-related patterns - these are NOT cards
        val accountPatterns = listOf(
            "a/c",           // Account abbreviation (e.g., "from HDFC Bank A/c 120092")
            "account",       // Full word account (e.g., "from HDFC Bank Account XX0093")
            "ac ",           // Account abbreviation with space
            "acc ",          // Account abbreviation
            "saving account",
            "current account",
            "savings a/c",
            "current a/c"
        )

        // If message contains account patterns, it's NOT a card transaction
        for (pattern in accountPatterns) {
            if (lowerMessage.contains(pattern)) {
                return false
            }
        }

        // SECOND: Check for actual card-specific patterns
        val cardPatterns = listOf(
            "card ending",
            "card xx",
            "debit card",
            "credit card",
            "card no.",
            "card number",
            "card *",
            "card x"
        )

        // Check for card patterns
        for (pattern in cardPatterns) {
            if (lowerMessage.contains(pattern)) {
                return true
            }
        }

        // Check for masked card number patterns (e.g., "XXXX1234", "*1234", "ending 1234")
        // BUT only if we haven't already excluded it as an account transaction
        if (lowerMessage.contains("ending") && MASKED_CARD.containsMatchIn(message)) {
            return true
        }

        return false
    }

    /**
     * Cleans merchant name by removing common suffixes and noise.
     */
    protected open fun cleanMerchantName(merchant: String): String {
        return merchant
            .replace(CompiledPatterns.Cleaning.TRAILING_PARENTHESES, "")
            .replace(CompiledPatterns.Cleaning.REF_NUMBER_SUFFIX, "")
            .replace(CompiledPatterns.Cleaning.DATE_SUFFIX, "")
            .replace(CompiledPatterns.Cleaning.UPI_SUFFIX, "")
            .replace(CompiledPatterns.Cleaning.TIME_SUFFIX, "")
            .replace(CompiledPatterns.Cleaning.TRAILING_DASH, "")
            .replace(CompiledPatterns.Cleaning.PVT_LTD, "")
            .replace(CompiledPatterns.Cleaning.LTD, "")
            .trim()
    }

    /**
     * Validates if the extracted merchant name is valid.
     */
    protected open fun isValidMerchantName(name: String): Boolean {
        val upper = name.uppercase().trim()
        val isBlockInstruction = upper in MERCHANT_STOP_WORDS ||
            upper.startsWith("BLOCK UPI") ||
            upper.startsWith("BLOCK CARD") ||
            upper.startsWith("BLOCK ACT") ||
            upper.startsWith("BLOCK A/C") ||
            upper.startsWith("BLOCK ACCOUNT") ||
            upper.startsWith("TO BLOCK") ||
            upper.startsWith("UPIBLOCK")

        return name.length >= Constants.Parsing.MIN_MERCHANT_NAME_LENGTH &&
            name.any { it.isLetter() } &&
            !isBlockInstruction &&
            !name.contains("@") // Not a UPI ID
    }
}
