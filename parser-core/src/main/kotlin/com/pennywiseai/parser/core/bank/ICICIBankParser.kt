package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for ICICI Bank SMS messages
 *
 * Supported formats:
 * - Debit: "Your account has been successfully debited with Rs xxx.00"
 * - Credit: "Acct XXxxx is credited with Rs xxx.00"
 * - UPI: "ICICI Bank Acct XXxxx debited for Rs xxx.00"
 * - Cash Deposit: "Cash deposit transaction of Rs xxx in ICICI Bank Account 1234XXXX1234 has been completed"
 * - AutoPay transactions
 * - Multi-currency: "USD 11.80 spent using ICICI Bank Card"
 *
 * Common senders: XX-ICICIB-S, ICICIB, ICICIBANK
 */
class ICICIBankParser : BaseIndianBankParser() {

    override fun getBankName() = "ICICI Bank"

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        // Skip non-transaction messages
        if (!isTransactionMessage(smsBody)) {
            return null
        }

        val amount = extractAmount(smsBody)
        if (amount == null) {
            return null
        }

        // Detect ICICI's dual-account transfer pattern (e.g. IMPS where the SMS
        // mentions both `Acct XX debited` and `Acct YY credited` in the same body).
        // This routes such SMS to TRANSFER so a later pipeline pass can dedupe
        // against the credit-side SMS using the IMPS/NEFT reference.
        val transferAccounts = extractTransferAccounts(smsBody)

        val type = if (transferAccounts != null) {
            TransactionType.TRANSFER
        } else {
            extractTransactionType(smsBody) ?: return null
        }

        // Extract currency dynamically for multi-currency support
        val currency = extractCurrencyFromMessage(smsBody) ?: "INR"

        // Extract available limit for credit card transactions
        val availableLimit = if (type == TransactionType.CREDIT) {
            val limit = extractAvailableLimit(smsBody)
            limit
        } else {
            null
        }

        val merchant = if (transferAccounts != null) {
            labelTransferRail(smsBody)
        } else {
            extractMerchant(smsBody, sender)
        }

        val account = transferAccounts?.first ?: extractAccountLast4(smsBody)
        val card = CARD_SPEND.find(smsBody)?.groupValues?.get(1) ?: CARD_DEBIT.find(smsBody)?.groupValues?.get(1)
        val reportedCredit = if (type == TransactionType.CREDIT && amount > BigDecimal.ZERO && card != null && card == account) {
            labeledCardAvailability(smsBody, AVAILABLE_CREDIT_LABEL, "INR")
        } else null

        return ParsedTransaction(
            amount = amount,
            type = type,
            merchant = merchant,
            reference = extractReference(smsBody),
            accountLast4 = account,
            balance = extractBalance(smsBody),
            creditLimit = availableLimit,
            smsBody = smsBody,
            sender = sender,
            timestamp = timestamp,
            bankName = getBankName(),
            isFromCard = detectIsCard(smsBody),
            currency = currency,
            // ICICI cards and accounts are kept in INR; a foreign spend doesn't change that.
            accountCurrency = if (currency != "INR") "INR" else null,
            fromAccount = transferAccounts?.first,
            toAccount = transferAccounts?.second,
            reportedAvailableCredit = reportedCredit
        )
    }

    private fun labelTransferRail(message: String): String = when {
        message.contains("IMPS", ignoreCase = true) -> "IMPS Transfer"
        message.contains("NEFT", ignoreCase = true) -> "NEFT Transfer"
        else -> "Account Transfer"
    }

    /**
     * Detects ICICI's `Acct XX debited ... & Acct YY credited` IMPS/NEFT pattern
     * and returns (fromAccount, toAccount) when both account references appear
     * in the same SMS and differ. Returns null otherwise so the regular type
     * extraction stays in charge.
     */
    private fun extractTransferAccounts(message: String): Pair<String, String>? {
        val debitedAcctPattern = Regex(
            """Acct\s+([X*\d]+)\s+(?:is\s+)?debited""",
            RegexOption.IGNORE_CASE
        )
        val creditedAcctPattern = Regex(
            """Acct\s+([X*\d]+)\s+(?:is\s+)?credited""",
            RegexOption.IGNORE_CASE
        )

        val debitedMatch = debitedAcctPattern.find(message) ?: return null
        val creditedMatch = creditedAcctPattern.find(message) ?: return null

        val fromAcct = extractLast4Digits(debitedMatch.groupValues[1])
        val toAcct = extractLast4Digits(creditedMatch.groupValues[1])

        if (fromAcct.isNullOrBlank() || toAcct.isNullOrBlank() || fromAcct == toAcct) {
            return null
        }
        return Pair(fromAcct, toAcct)
    }

    /**
     * Extract currency from ICICI transaction messages
     * Handles formats like "USD 11.80 spent" or "EUR 50.00 spent"
     */
    private fun extractCurrencyFromMessage(message: String): String? {
        // Pattern for "USD 11.80 spent" format
        // Same optional integer part as extractAmount — "USD .28 spent" has to
        // match here too, or the amount is tagged INR.
        val currencySpentPattern = Regex(
            """([A-Z]{3})\s+(?:[0-9,]+(?:\.\d{1,2})?|\.\d{1,2})\s+(?:spent|is\s+debited)""",
            RegexOption.IGNORE_CASE
        )
        currencySpentPattern.find(message)?.let { match ->
            val currency = match.groupValues[1].uppercase()
            // Validate it's a valid currency code (3 letters, not month abbreviations)
            if (currency.length == 3 &&
                !currency.matches(MONTH_ABBREVIATION)
            ) {
                return currency
            }
        }

        // Pattern for other formats if needed in future
        // Could add more patterns here

        return null
    }

    override fun canHandle(sender: String): Boolean {
        val normalizedSender = sender.uppercase()
        return normalizedSender.contains("ICICI")
    }

    override fun extractAmount(message: String): BigDecimal? {
        // Pattern 1: Multi-currency support - "USD 11.80 spent" or "EUR 50.00 spent"
        // The integer part is optional: ICICI prints sub-unit amounts as
        // "USD .28 spent". Without this the pattern missed the real amount and
        // a later pattern picked up "Avl Limit: INR 3,85,664.53" instead.
        // Also "GBP 1,202.00 is debited on ICICI Bank Credit Card …" (#888).
        val multiCurrencySpentPattern = Regex(
            """[A-Z]{3}\s+((?:[0-9,]+(?:\.\d{1,2})?|\.\d{1,2}))\s+(?:spent|is\s+debited)""",
            RegexOption.IGNORE_CASE
        )
        multiCurrencySpentPattern.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 2: "Rs xxx.xx spent" or "INR xxx.xx spent" (for INR card transactions)
        val inrSpentPattern = Regex(
            """(?:Rs\.?|INR)\s+((?:[0-9,]+(?:\.\d{1,2})?|\.\d{1,2}))\s+spent""",
            RegexOption.IGNORE_CASE
        )
        inrSpentPattern.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 2: "debited with Rs xxx.00"
        val debitWithPattern = Regex(
            """debited\s+with\s+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        debitWithPattern.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 3: "debited for Rs xxx.00"
        val debitForPattern = Regex(
            """debited\s+for\s+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        debitForPattern.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 4: "credited with Rs xxx.00"
        val creditWithPattern = Regex(
            """credited\s+with\s+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        creditWithPattern.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 5: "credited:Rs. xxx.xx" (colon format for cash deposits)
        val creditColonPattern = Regex(
            """credited:\s*Rs\.?\s*([0-9,]+(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        creditColonPattern.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Fall back to base class patterns
        return super.extractAmount(message)
    }

    override fun extractMerchant(message: String, sender: String): String? {
        // Credit card: "… is debited on ICICI Bank Credit Card XX0000 on 17-Jan-22.
        // Info: Amazon. Available Limit: …" (#887). Ends at the trailer clause, not
        // the first period, so "WWW.AMAZON.IN" stays whole.
        Regex(
            // Prepaid card writes "Info- MERCHANT. The Available Balance is …".
            """\bInfo[:\-]\s*(.+?)\.\s+(?:The\s+)?(?:Available|Avl|Call|Not\s+you)\b""",
            RegexOption.IGNORE_CASE
        ).find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) return merchant
        }

        // UPI from the phone app, since December 2026: "… on 25-Dec-26 at 08:59:27 for payment
        // received from NAME via UPI App" and "… for payment to NAME from UPI App".
        Regex(
            """\bfor\s+payment\s+(?:to|received\s+from)\s+(.+?)\s+(?:from|via)\s+UPI\s+App\b""",
            RegexOption.IGNORE_CASE
        ).find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) return merchant
        }

        // Pattern 0b: Incoming NEFT credit - "Info NEFT-<refcode>-<PAYER NAME>"
        // The payer name follows the NEFT reference code (after the last hyphen),
        // e.g. "Info NEFT-FDRLM4175907234-JOHN JOSE." -> "JOHN JOSE".
        val neftCreditPattern = Regex(
            """Info\s+NEFT-[A-Za-z0-9]+-(.+?)(?:\.|$)""",
            RegexOption.IGNORE_CASE
        )
        neftCreditPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 1: Salary transactions - "Info INF*...*...* SAL ..."
        // Example: "Info INF*000169831922*IQBO SAL FE"
        val salaryPattern = Regex(
            """Info\s+INF\*[^*]+\*[^*]*SAL[^.]*""",
            RegexOption.IGNORE_CASE
        )
        if (salaryPattern.find(message) != null) {
            return "Salary"
        }

        // Pattern 2: NFS Cash Withdrawal - various ATM withdrawal formats
        // Examples: "NFSCASH WDL", "NFS CASH WDL", "NFS*CASH WDL*", "CASH WDL"
        if (message.contains("NFSCASH WDL", ignoreCase = true) ||
            message.contains("NFS CASH WDL", ignoreCase = true) ||
            message.contains("NFS*CASH WDL", ignoreCase = true) ||
            message.contains("CASH WDL", ignoreCase = true) ||
            message.contains("NFSCASH", ignoreCase = true)
        ) {
            return "Cash Withdrawal"
        }

        // Pattern 2a: ATM cash withdrawal marker - "CAM*<code>*"
        // ICICI uses a "CAM*<terminal/ref code>*" token to mark cash withdrawals.
        // Emit a clean label instead of the raw marker code.
        // Closing "*" is optional — some variants omit it.
        val camWithdrawalPattern = Regex(
            """\bCAM\*[A-Za-z0-9]+\*?""",
            RegexOption.IGNORE_CASE
        )
        if (camWithdrawalPattern.find(message) != null) {
            return "ATM Withdrawal"
        }

        // iWish, ICICI's flexible recurring deposit: "InfoINF*IWISH <goal name>"
        if (IWISH_DEPOSIT.containsMatchIn(message)) return "ICICI Bank iWish"

        // Pattern 2b: Bill-pay biller - "InfoBIL*<biller name>"
        // ICICI's generic bill-pay format. The biller name runs until the
        // sentence boundary: a ".", the "Avl/Avb Bal" balance clause, or end of
        // segment — so the capture doesn't absorb the tail when the "." is absent.
        val infoBilPattern = Regex(
            """InfoBIL\*(.+?)(?=\.|\s*Av[bl]\s*Bal|$)""",
            RegexOption.IGNORE_CASE
        )
        infoBilPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 3: Card transactions - "on DD-Mon-YY at MERCHANT NAME. Avl" or "on DD-Mon-YY on MERCHANT NAME"
        val cardMerchantPattern = Regex(
            """on\s+\d{1,2}-\w{3}-\d{2}\s+(?:at|on)\s+([^.]+?)(?:\.|\s+Avl|$)""",
            RegexOption.IGNORE_CASE
        )
        cardMerchantPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern: "for UPI-REFNO-MERCHANT" (credit card UPI transactions)
        val upiMerchantPattern = Regex(
            """for\s+UPI-\d+-([A-Za-z][\w\s]*?)(?:\.|$|\s+To\s)""",
            RegexOption.IGNORE_CASE
        )
        upiMerchantPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 3: ACH/NACH dividend payments - "Info ACH*COMPANY NAME*XXX"
        val achNachPattern = Regex(
            """Info\s+(?:ACH|NACH)\*([^*]+)\*""",
            RegexOption.IGNORE_CASE
        )
        achNachPattern.find(message)?.let { match ->
            val companyName = cleanMerchantName(match.groupValues[1].trim())
            // Append "Dividend" to make categorization clear
            return "$companyName Dividend"
        }

        // Pattern 3: "towards <merchant> for"
        val towardsPattern = Regex(
            """towards\s+([^.\n]+?)\s+for""",
            RegexOption.IGNORE_CASE
        )
        towardsPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 4: "from <name>. UPI"
        val fromUpiPattern = Regex(
            """from\s+([^.\n]+?)\.\s*UPI""",
            RegexOption.IGNORE_CASE
        )
        fromUpiPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 5: "; <name> credited. UPI"
        val creditedPattern = Regex(
            """;\s*([^.\n]+?)\s+credited\.\s*UPI""",
            RegexOption.IGNORE_CASE
        )
        creditedPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 6: Cash deposit via "Info BY CASH" pattern
        if (message.contains("Info BY CASH", ignoreCase = true)) {
            return "Cash Deposit"
        }

        // Pattern 7: AutoPay specific - extract service name
        if (message.contains("AutoPay", ignoreCase = true)) {
            // Look for common AutoPay services
            val lowerMessage = message.lowercase()
            return when {
                lowerMessage.contains("google play") -> "Google Play Store"
                lowerMessage.contains("netflix") -> "Netflix"
                lowerMessage.contains("spotify") -> "Spotify"
                lowerMessage.contains("amazon prime") -> "Amazon Prime"
                lowerMessage.contains("disney") || lowerMessage.contains("hotstar") -> "Disney+ Hotstar"
                lowerMessage.contains("youtube") -> "YouTube Premium"
                else -> "AutoPay Subscription"
            }
        }

        // Fall back to base class patterns
        return super.extractMerchant(message, sender)
    }

    override fun extractAccountLast4(message: String): String? {
        super.extractAccountLast4(message)?.let { return it }
        // Pattern 1: "ICICI Bank Card XXNNNN"
        val cardPattern = Regex(
            """ICICI\s+Bank\s+Card\s+([X*\d]+)""",
            RegexOption.IGNORE_CASE
        )
        cardPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // Pattern 2: "ICICI Bank Credit Card XX1234"
        val creditCardPattern = Regex(
            """ICICI\s+Bank\s+Credit\s+Card\s+([X*\d]+)""",
            RegexOption.IGNORE_CASE
        )
        creditCardPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // Pattern 3: "ICICI Bank Account XXNNNN"
        val accountPattern = Regex(
            """ICICI\s+Bank\s+Account\s+([X*\d]+)""",
            RegexOption.IGNORE_CASE
        )
        accountPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // Pattern 4: "ICICI Bank Acct XXNNNN"
        val bankAcctPattern = Regex(
            """ICICI\s+Bank\s+Acct\s+([X*\d]+)""",
            RegexOption.IGNORE_CASE
        )
        bankAcctPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // Pattern 5: "ICICI Bank Acc XX921"
        val bankAccPattern = Regex(
            """ICICI\s+Bank\s+Acc\s+([X*\d]+)""",
            RegexOption.IGNORE_CASE
        )
        bankAccPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // Pattern 6: "Acct XX1234" or "Acct *1234"
        val acctPattern = Regex(
            """Acct\s+([X*\d]+)(?:\s|$|[,;.])""",
            RegexOption.IGNORE_CASE
        )
        acctPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // Pattern 7: "Acc XX921"
        val accPattern = Regex(
            """Acc\s+([X*\d]+)(?:\s|$|[,;.])""",
            RegexOption.IGNORE_CASE
        )
        accPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        return null
    }

    override fun extractBalance(message: String): BigDecimal? {
        // Pattern 1: "Available Balance is Rs. 28,076.14" (ICICI-specific format with "is")
        val availBalIsPattern = Regex(
            """Available\s+Balance\s+is\s+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        availBalIsPattern.find(message)?.let { match ->
            val balanceStr = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(balanceStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 2: "Avl Bal Rs 10,000.00" or "Avb Bal Rs 10,000.00" (typo variant)
        val avlBalPattern = Regex(
            """Av[lb]\s+Bal\s+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        avlBalPattern.find(message)?.let { match ->
            val balanceStr = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(balanceStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 3: "Updated Bal: Rs 5,000.00"
        val updatedBalPattern = Regex(
            """Updated\s+Bal[:\s]+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        updatedBalPattern.find(message)?.let { match ->
            val balanceStr = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(balanceStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Fall back to base class
        return super.extractBalance(message)
    }

    override fun extractReference(message: String): String? {
        // Pattern 0: "IMPS:xxxxx" — keep ahead of UPI so dual-rail SMS pick the IMPS ref
        val impsPattern = Regex(
            """IMPS:([A-Za-z0-9]+)""",
            RegexOption.IGNORE_CASE
        )
        impsPattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Pattern 1: "RRN 1xxxxx3xxxxx"
        val rrnPattern = Regex(
            """RRN\s+([A-Za-z0-9]+)""",
            RegexOption.IGNORE_CASE
        )
        rrnPattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Pattern 2: "UPI:5xxxxx8xxxxx"
        val upiPattern = Regex(
            """UPI:([A-Za-z0-9]+)""",
            RegexOption.IGNORE_CASE
        )
        upiPattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Pattern 3: "transaction reference no.MCDA001746000000"
        val txnRefPattern = Regex(
            """transaction\s+reference\s+no\.?([A-Z0-9]+)""",
            RegexOption.IGNORE_CASE
        )
        txnRefPattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Fall back to base class
        return super.extractReference(message)
    }

    override fun isTransactionMessage(message: String): Boolean {
        // The "inr" keyword below would otherwise accept OTPs ("OTP for INR 478.00 ...").
        if (isNonTransactionMessage(message)) return false

        val lowerMessage = message.lowercase()

        // Skip cash deposit confirmation messages (these are duplicates)
        // We only want to process the actual credit notification
        if (lowerMessage.contains("cash deposit transaction") &&
            lowerMessage.contains("has been completed")
        ) {
            return false // Skip this confirmation message
        }

        // "Your AutoPay mandate … is successfully created towards X … for Rs Y": permission for
        // later debits, each of which has its own SMS.
        if (lowerMessage.contains("mandate") && lowerMessage.contains("successfully created")) {
            return false
        }

        // Skip credit card bill payment confirmations - these are transfers between own accounts
        // Example: "Payment of Rs 26,266.00 has been received on your ICICI Bank Credit Card XX9006..."
        if (lowerMessage.contains("has been received on your icici bank credit card")) {
            return false // This is a credit card bill payment, not a transaction
        }

        // Check for ICICI-specific transaction keywords
        val iciciKeywords = listOf(
            "debited with",
            "debited for",
            "credited with",
            "credited:",  // For "credited:Rs." format
            "autopay",
            "your account has been",
            "inr", // For "INR xxx spent" pattern
            "spent using" // For card transactions
        )

        // If any ICICI-specific pattern is found, it's likely a transaction
        // BUT make sure it's not a future transaction (already filtered above)
        if (iciciKeywords.any { lowerMessage.contains(it) }) {
            return true
        }

        // Fall back to base class for standard checks
        return super.isTransactionMessage(message)
    }

    override fun extractTransactionType(message: String): TransactionType? {
        val lowerMessage = message.lowercase()

        // Credit card transactions - both "ICICI Bank Credit Card" and "ICICI Bank Card" with spent
        if ((lowerMessage.contains("icici bank credit card") ||
                (lowerMessage.contains("icici bank card") && lowerMessage.contains("spent"))) &&
            (lowerMessage.contains("spent") || lowerMessage.contains("debited"))
        ) {
            return TransactionType.CREDIT
        }

        // Cash deposit via "Info BY CASH" is income
        if (lowerMessage.contains("info by cash")) {
            return TransactionType.INCOME
        }

        // Fall back to base class for standard checks
        return super.extractTransactionType(message)
    }

    override fun isInvestmentTransaction(lowerMessage: String): Boolean =
        (IWISH_DEPOSIT.containsMatchIn(lowerMessage) && lowerMessage.contains("debited")) ||
            super.isInvestmentTransaction(lowerMessage)

    private companion object {
        const val SPEND_AMOUNT = """(?:[0-9,]+(?:\.\d{1,2})?|\.\d{1,2})"""
        val IWISH_DEPOSIT = Regex("""\bInfo\s*INF\*IWISH\b""", RegexOption.IGNORE_CASE)
        val CARD_SPEND = Regex(
            """^\s*[A-Z]{3}\s+$SPEND_AMOUNT\s+spent\s+using\s+ICICI\s+Bank\s+Card\s+[X*]*([0-9]{4})(?!\d)""",
            RegexOption.IGNORE_CASE
        )
        val CARD_DEBIT = Regex(
            """^\s*Dear\s+Customer,\s*[A-Z]{3}\s+$SPEND_AMOUNT\s+is\s+debited\s+on\s+ICICI\s+Bank\s+Credit\s+Card\s+[X*]*([0-9]{4})(?!\d)""",
            RegexOption.IGNORE_CASE
        )
        val AVAILABLE_CREDIT_LABEL = Regex("""\b(?:Avl|Available)\s+Limit\s*:""", RegexOption.IGNORE_CASE)
        val MONTH_ABBREVIATION = Regex("^(JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)$")
    }
}
