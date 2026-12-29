package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.CompiledPatterns
import com.pennywiseai.parser.core.MandateInfo
import com.pennywiseai.parser.core.TransactionType
import kotlinx.datetime.LocalDateTime
import java.math.BigDecimal

/**
 * HDFC Bank specific parser.
 * Handles HDFC's unique message formats including:
 * - Standard debit/credit messages
 * - UPI transactions with VPA details
 * - Salary credits with company names
 * - E-Mandate notifications
 * - Card transactions
 */
class HDFCBankParser : BaseIndianBankParser() {

    override fun getBankName() = "HDFC Bank"

    override fun canHandle(sender: String): Boolean {
        val upperSender = sender.uppercase()

        // Common HDFC sender IDs
        val hdfcSenders = setOf(
            "HDFCBK",
            "HDFCBANK",
            "HDFC",
            "HDFCB",
            "HDFC EMAIL" // alert emails read from Gmail (app BankEmailSenders)
        )

        // Direct match
        if (upperSender in hdfcSenders) return true

        // DLT patterns
        return CompiledPatterns.HDFC.DLT_PATTERNS.any { it.matches(upperSender) }
    }

    override fun extractMerchant(message: String, sender: String): String? {
        // The UPI credit email lists "b. Sender: NAME (VPA: name@bank)"
        UPI_CREDIT_EMAIL_SENDER.find(message)?.let { m ->
            cleanMerchantName(m.groupValues[1].trim()).takeIf { it.isNotEmpty() }?.let { return it }
        }
        // Reversal/refund format: "... By AMAZON        000 On 2026-08-21:..." —
        // HDFC right-pads the merchant name with spaces before a trailing code,
        // so capture up to that run of spaces (or " On "). (#698)
        if (message.contains("reversed", ignoreCase = true) ||
            message.contains("reversal", ignoreCase = true)
        ) {
            REVERSAL_BY_MERCHANT.find(message)?.let { match ->
                val merchant = cleanMerchantName(match.groupValues[1].trim())
                if (merchant.isNotEmpty()) {
                    return merchant
                }
            }
        }

        // HDFC Bank Card spends: "Spent Rs.xxx From HDFC Bank Card xxxx At [MERCHANT] On xxx",
        // and the credit-card form "Spent Rs.xxx On HDFC Bank Card xxxx At ..[MERCHANT] On xxx",
        // which pads the name with leading dots and marks a truncated name with "_".
        if ((
                message.contains("From HDFC Bank Card", ignoreCase = true) ||
                    (
                        message.startsWith("Spent", ignoreCase = true) &&
                            message.contains("On HDFC Bank Card", ignoreCase = true)
                        )
                ) &&
            message.contains(" At ", ignoreCase = true) &&
            message.contains(" On ", ignoreCase = true)
        ) {
            // Merchant runs from "At" to the "On" before the date, so a name like
            // "GAME ON" survives; fall back to the next plain " On ".
            val atIndex = message.indexOf(" At ", ignoreCase = true)
            val onIndex = if (atIndex == -1) {
                -1
            } else {
                CARD_SPEND_ON_DATE.find(message, atIndex + 4)?.range?.first
                    ?: message.indexOf(" On ", atIndex + 4, ignoreCase = true)
            }
            if (atIndex != -1 && onIndex != -1) {
                val merchant = message.substring(atIndex + 4, onIndex).trim().trim('.', '_').trim()
                if (merchant.isNotEmpty()) {
                    return cleanMerchantName(merchant)
                }
            }
        }

        // Check for "Txn Rs.X On HDFC Bank Card At [MERCHANT] by UPI" format
        if (message.contains("Txn", ignoreCase = true) &&
            message.contains("At ", ignoreCase = true) &&
            message.contains("Card", ignoreCase = true)
        ) {
            TXN_AT_MERCHANT.find(message)?.let { match ->
                val merchant = match.groupValues[1].trim()
                if (merchant.isNotEmpty()) {
                    return cleanMerchantName(merchant)
                }
            }
        }

        // Check for ATM withdrawals - extract location
        if (message.contains("withdrawn", ignoreCase = true)) {
            // Pattern: "At +18 Random Location" or "At ATM Location On"
            ATM_LOCATION.find(message)?.let { match ->
                val location = match.groupValues[1].trim()
                return if (location.isNotEmpty()) {
                    "ATM at ${cleanMerchantName(location)}"
                } else {
                    "ATM"
                }
            }
            return "ATM" // Fallback if no location found
        }

        // Check for generic ATM mentions (without "withdrawn")
        if (message.contains("ATM", ignoreCase = true)) {
            return "ATM"
        }

        // For credit card transactions (with BLOCK CC/PCC instruction), extract merchant after "At"
        if (message.contains("card", ignoreCase = true) &&
            message.contains(" at ", ignoreCase = true) &&
            BLOCK_CC_INSTRUCTION.containsMatchIn(message.lowercase())
        ) {
            // Pattern for "at [merchant] by/via UPI" or just "at [merchant]"
            BLOCK_CC_AT_MERCHANT.find(message)?.let { match ->
                val merchant = match.groupValues[1].trim()
                // For UPI VPA, extract the part before @ (e.g., "paytmqr" from "paytmqr@paytm")
                val cleanedMerchant = if (merchant.contains("@")) {
                    val vpaName = merchant.substringBefore("@").trim()
                    // Clean up common UPI prefixes/suffixes
                    when {
                        vpaName.endsWith("qr", ignoreCase = true) -> vpaName.dropLast(2)
                        else -> vpaName
                    }
                } else {
                    merchant
                }
                val finalMerchant = cleanMerchantName(cleanedMerchant)
                // A VPA prefix may be all digits ("0000000000@axis"), which
                // isValidMerchantName rejects; keep it when it came from a VPA.
                if (finalMerchant.isNotEmpty() && (merchant.contains("@") || isValidMerchantName(finalMerchant))) {
                    return finalMerchant
                }
            }
        }

        if (message.contains("NetBanking", ignoreCase = true)) {
            NETBANKING_MERCHANT.find(message)?.let { match ->
                val merchant = cleanMerchantName(match.groupValues[1].trim())
                if (merchant.isNotEmpty()) {
                    return merchant
                }
            }
        }

        // Try HDFC specific patterns

        // Pattern 0: NEFT/RTGS credit - "for NEFT Cr-IFSCCODE-COMPANY NAME-BENEFICIARY-REF"
        if (message.contains("NEFT", ignoreCase = true) || message.contains("RTGS", ignoreCase = true)) {
            NEFT_CREDIT_MERCHANT.find(message)?.let { match ->
                val merchant = match.groupValues[1].trim()
                if (merchant.isNotEmpty() && !merchant.all { it.isDigit() }) {
                    return cleanMerchantName(merchant)
                }
            }
        }

        // Pattern 1: Salary credit - "for XXXXX-ABC-XYZ MONTH SALARY-COMPANY NAME"
        if (message.contains("SALARY", ignoreCase = true) && message.contains(
                "deposited",
                ignoreCase = true
            )
        ) {
            CompiledPatterns.HDFC.SALARY_PATTERN.find(message)?.let { match ->
                return cleanMerchantName(match.groupValues[1].trim())
            }

            // Simpler salary pattern
            CompiledPatterns.HDFC.SIMPLE_SALARY_PATTERN.find(message)?.let { match ->
                val merchant = match.groupValues[1].trim()
                if (merchant.isNotEmpty() && !merchant.all { it.isDigit() }) {
                    return cleanMerchantName(merchant)
                }
            }
        }

        // "deposited in … for Interest paid till …" / "… for FT- <ref> - PAYER NAME DSCNB A/C -.Avl bal"
        if (message.contains("deposited", ignoreCase = true)) {
            if (message.contains("for Interest paid", ignoreCase = true)) return "Interest"
            FUND_TRANSFER_PAYER.find(message)?.let { match ->
                val merchant = cleanMerchantName(match.groupValues[1].trim())
                if (isValidMerchantName(merchant)) return merchant
            }
        }

        // Pattern 2: "Info: UPI/merchant/category" format
        if (message.contains("Info:", ignoreCase = true)) {
            CompiledPatterns.HDFC.INFO_PATTERN.find(message)?.let { match ->
                val merchant = match.groupValues[1].trim()
                if (merchant.isNotEmpty() && !merchant.equals("UPI", ignoreCase = true)) {
                    return cleanMerchantName(merchant)
                }
            }
        }

        // Pattern 3: "VPA merchant@bank (Merchant Name)" format
        if (message.contains("VPA", ignoreCase = true)) {
            // Special case for UPI credit: "from VPA username@provider (UPI reference)" or "from VPA username@provider (UPI reference)"
            if (message.contains("from VPA", ignoreCase = true) && message.contains(
                    "credited",
                    ignoreCase = true
                )
            ) {
                FROM_VPA_USERNAME.find(message)?.let { match ->
                    val vpaUsername = match.groupValues[1].trim()
                    if (vpaUsername.isNotEmpty()) {
                        return cleanMerchantName(vpaUsername)
                    }
                }
            }

            // First try to get name in parentheses
            CompiledPatterns.HDFC.VPA_WITH_NAME.find(message)?.let { match ->
                return cleanMerchantName(match.groupValues[1].trim())
            }

            // Then try just the VPA username part
            CompiledPatterns.HDFC.VPA_PATTERN.find(message)?.let { match ->
                val vpaName = match.groupValues[1].trim()
                if (vpaName.length > 3 && !vpaName.all { it.isDigit() }) {
                    return cleanMerchantName(vpaName)
                }
            }
        }

        // Pattern 4: "spent on Card XX1234 at merchant on date"
        if (message.contains("spent on Card", ignoreCase = true)) {
            CompiledPatterns.HDFC.SPENT_PATTERN.find(message)?.let { match ->
                return cleanMerchantName(match.groupValues[1].trim())
            }
        }

        // Pattern 5: "debited for merchant on date"
        if (message.contains("debited for", ignoreCase = true)) {
            CompiledPatterns.HDFC.DEBIT_FOR_PATTERN.find(message)?.let { match ->
                return cleanMerchantName(match.groupValues[1].trim())
            }
        }

        // Pattern 6: "To merchant name" (for UPI mandate)
        if (message.contains("UPI Mandate", ignoreCase = true)) {
            CompiledPatterns.HDFC.MANDATE_PATTERN.find(message)?.let { match ->
                return cleanMerchantName(match.groupValues[1].trim())
            }
        }

        // Pattern 7: "towards [Merchant Name]" (for payment alerts)
        if (message.contains("towards", ignoreCase = true)) {
            TOWARDS_MERCHANT.find(message)?.let { match ->
                val merchant = match.groupValues[1].trim()
                if (merchant.isNotEmpty()) {
                    return cleanMerchantName(merchant)
                }
            }
        }

        // Pattern 8: "For: [Description]" (for payment alerts)
        if (message.contains("For:", ignoreCase = true)) {
            FOR_COLON_MERCHANT.find(message)?.let { match ->
                val merchant = match.groupValues[1].trim()
                if (merchant.isNotEmpty()) {
                    return cleanMerchantName(merchant)
                }
            }
        }

        // Pattern 9: "for [Merchant Name]" (for future debit notifications)
        if (message.contains("for ", ignoreCase = true) && message.contains(
                "will be debited",
                ignoreCase = true
            )
        ) {
            FOR_MERCHANT.find(message)?.let { match ->
                val merchant = match.groupValues[1].trim()
                if (merchant.isNotEmpty()) {
                    return cleanMerchantName(merchant)
                }
            }
        }

        // "Refund initiated: ... To receive your Refund,please update ..." names no merchant;
        // the generic "To <name>" rule would read "receive your" as one.
        if (message.startsWith("Refund initiated", ignoreCase = true)) return null

        // Fall back to generic extraction
        return super.extractMerchant(message, sender)
    }

    // The BLOCK instruction names the card type, so it marks a card even when the
    // body only says "used on HDFC Bank PIXEL Card" (no "credit card" wording).
    override fun detectIsCard(message: String): Boolean =
        Regex("""\bblock\s?(?:p?cc|dc)\b""", RegexOption.IGNORE_CASE).containsMatchIn(message) ||
            super.detectIsCard(message)

    override fun extractTransactionType(message: String): TransactionType? {
        val lowerMessage = message.lowercase()

        // Use base class investment detection
        if (isInvestmentTransaction(lowerMessage)) {
            return TransactionType.INVESTMENT
        }

        return when {
            // Reversals return money to the account — on a credit card this pays
            // down the outstanding balance (INCOME semantics in BalanceCalculator),
            // so classify it before the debit/expense keywords below. (#698)
            lowerMessage.contains("reversed") || lowerMessage.contains("reversal") -> TransactionType.INCOME

            // Credit card transactions - ONLY if message contains CC or PCC indicators
            // Any transaction with BLOCK CC or BLOCK PCC is a credit card transaction.
            // The space is optional: PIXEL cards write "SMS BLOCKPCC 1234".
            BLOCK_CC_INSTRUCTION.containsMatchIn(lowerMessage) -> TransactionType.CREDIT

            // "INR X deposited in HDFC Bank A/c … for Interest paid till …" — money in.
            // Checked before the expense keywords: the narration's "paid" would
            // otherwise make an interest credit an expense.
            lowerMessage.contains("deposited in") -> TransactionType.INCOME

            // Legacy pattern for older format that explicitly says "spent on card"
            lowerMessage.contains("spent on card") && !lowerMessage.contains("block dc") -> TransactionType.CREDIT

            // Credit card bill payments (these are regular expenses from bank account)
            lowerMessage.contains("payment") && lowerMessage.contains("credit card") -> TransactionType.EXPENSE
            lowerMessage.contains("towards") && lowerMessage.contains("credit card") -> TransactionType.EXPENSE

            lowerMessage.contains("payment successful") -> TransactionType.EXPENSE

            // HDFC specific: "Sent Rs.X From HDFC Bank"
            lowerMessage.contains("sent") && lowerMessage.contains("from hdfc") -> TransactionType.EXPENSE

            // HDFC specific: "Spent Rs.X From HDFC Bank Card" (debit card transactions)
            lowerMessage.contains("spent") && lowerMessage.contains("from hdfc bank card") -> TransactionType.EXPENSE

            // Standard expense keywords
            lowerMessage.contains("debited") -> TransactionType.EXPENSE
            // Wallet spend: "Rs.50 Deducted From <wallet> On … Bal: Rs.…" (#1136)
            lowerMessage.contains("deducted") -> TransactionType.EXPENSE
            lowerMessage.contains("withdrawn") && !lowerMessage.contains("block cc") -> TransactionType.EXPENSE
            lowerMessage.contains("spent") && !lowerMessage.contains("card") -> TransactionType.EXPENSE
            lowerMessage.contains("charged") -> TransactionType.EXPENSE
            lowerMessage.contains("paid") -> TransactionType.EXPENSE
            lowerMessage.contains("purchase") -> TransactionType.EXPENSE

            // Income keywords
            lowerMessage.contains("credited") -> TransactionType.INCOME
            lowerMessage.contains("deposited") -> TransactionType.INCOME
            lowerMessage.contains("received") -> TransactionType.INCOME
            lowerMessage.contains("refund") -> TransactionType.INCOME
            lowerMessage.contains("cashback") && !lowerMessage.contains("earn cashback") -> TransactionType.INCOME

            else -> null
        }
    }

    override fun extractReference(message: String): String? {
        // HDFC specific reference patterns
        val hdfcPatterns = listOf(
            REFERENCE_NUMBER_IS,
            CompiledPatterns.HDFC.REF_SIMPLE,
            CompiledPatterns.HDFC.UPI_REF_NO,
            CompiledPatterns.HDFC.REF_NO,
            CompiledPatterns.HDFC.REF_END
        )

        for (pattern in hdfcPatterns) {
            pattern.find(message)?.let { match ->
                return match.groupValues[1].trim()
            }
        }

        // Fall back to generic extraction
        return super.extractReference(message)
    }

    override fun extractAccountLast4(message: String): String? {
        super.extractAccountLast4(message)?.let { return it }
        ACCOUNT_ENDING_LAST4.find(message)?.let { return it.groupValues[1] }
        // Pattern for "Card x####" format in withdrawals — already exactly 4 digits
        CARD_X_LAST4.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Pattern for "HDFC Bank Credit Card ####" / "HDFC Bank Debit Card ####"
        // (refund SMS uses this format without the `x` mask prefix). The `\b`
        // after the capture group prevents us from greedily grabbing the
        // first 4 of a longer digit run, which would return the wrong
        // last-4 if HDFC ever uses 5+ digits.
        PLAIN_CARD_LAST4.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // "BLOCK DC ####" / "BLOCK CC ####" / "BLOCKPCC ####" — the card's last 4.
        // PIXEL credit cards only name the card here ("SMS BLOCKPCC 1234").
        BLOCK_CARD_LAST4.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Pattern for "HDFC Bank XXNNNN" format — require mask prefix, cap digits
        HDFC_BANK_ACCOUNT_MASK.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // HDFC specific patterns from CompiledPatterns
        val hdfcPatterns = listOf(
            CompiledPatterns.HDFC.ACCOUNT_DEPOSITED,
            CompiledPatterns.HDFC.ACCOUNT_FROM,
            CompiledPatterns.HDFC.ACCOUNT_SIMPLE,
            CompiledPatterns.HDFC.ACCOUNT_GENERIC
        )

        for (pattern in hdfcPatterns) {
            pattern.find(message)?.let { match ->
                return extractLast4Digits(match.groupValues[1])
            }
        }

        return null
    }

    override fun extractBalance(message: String): BigDecimal? {
        // HDFC specific pattern for "Avl bal:INR NNNN.NN"
        AVL_BAL_INR.find(message)?.let { match ->
            val balanceStr = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(balanceStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern for "Available Balance: INR NNNN.NN"
        AVAILABLE_BAL_INR.find(message)?.let { match ->
            val balanceStr = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(balanceStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern for "Bal Rs.NNNN.NN" or "Bal Rs NNNN.NN"
        BAL_RS.find(message)?.let { match ->
            val balanceStr = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(balanceStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Fall back to base class patterns for Rs format
        return super.extractBalance(message)
    }

    /** The daily balance email gives the day's closing balance: "as of 18-DEC-26" (or "as on") reads as that day's end. */
    override fun parseBalanceUpdate(message: String): BaseBalanceUpdateInfo? {
        val info = super.parseBalanceUpdate(message) ?: return null
        val asOf = BALANCE_AS_OF.find(message)?.let { m ->
            val month = MONTHS.indexOf(m.groupValues[2].lowercase()) + 1
            runCatching { LocalDateTime(2000 + m.groupValues[3].toInt(), month, m.groupValues[1].toInt(), 23, 59, 59) }.getOrNull()
        }
        return info.copy(asOfDate = asOf)
    }

    override fun isTransactionMessage(message: String): Boolean {
        // PayZapp Wallet movements belong to the wallet's own account (PayZappWalletParser, #1678)
        if (PayZappWalletParser.isWalletMessage(message)) return false

        // Skip E-Mandate notifications
        if (isEMandateNotification(message)) {
            return false
        }

        // Skip future debit notifications (these are subscription alerts, not transactions)
        if (isFutureDebitNotification(message)) {
            return false
        }

        val lowerMessage = message.lowercase()

        // Skip NACH mandate processing notifications (not actual transactions)
        if (lowerMessage.contains("nach mandate") && lowerMessage.contains("received") &&
            lowerMessage.contains("for processing")
        ) {
            return false
        }

        // Skip bill alert notifications (these are reminders for future payments, not transactions)
        // Example: "New Bill Alert: Your ... Bill ... is due on ..."
        if (lowerMessage.contains("bill alert") ||
            (lowerMessage.contains("bill") && lowerMessage.contains("is due on"))
        ) {
            return false
        }

        // Check for payment alerts (current transactions)
        if (lowerMessage.contains("payment alert")) {
            // Make sure it's not a future debit
            if (!lowerMessage.contains("will be")) {
                return true
            }
        }

        // Skip payment request messages (the shared skip-list below covers the rest)
        if (lowerMessage.contains("to pay, download")) {
            return false
        }

        // Skip credit card payment confirmations
        if (lowerMessage.contains("received towards your credit card")) {
            return false
        }

        // Skip credit card payment credited notifications
        if (lowerMessage.contains("payment") &&
            lowerMessage.contains("credited to your card")
        ) {
            return false
        }

        // Shared skip-list (OTP, promos, payment requests, reminders, IPO
        // blocking, e-vouchers). This used to be a local copy that drifted.
        if (isNonTransactionMessage(message)) {
            return false
        }

        // HDFC specific transaction keywords
        val hdfcTransactionKeywords = listOf(
            "debited", "credited", "withdrawn", "deposited",
            "spent", "received", "transferred", "paid",
            "sent", // HDFC uses "Sent Rs.X From HDFC Bank"
            "deducted", // Add support for "deducted from" pattern
            "txn", // HDFC uses "Txn Rs.X" for card transactions
            "used on", // PIXEL credit card: "Rs X used on HDFC Bank PIXEL Card at M on …"
            "refund", // "Refund initiated: Amt: Rs.X on HDFC Bank Credit Card ####"
            "reversed", // "Transaction Reversed!On HDFC Bank CREDIT Card ####" (#698)
            "reversal",
            "payment successful"
        )

        if (hdfcTransactionKeywords.any { lowerMessage.contains(it) }) {
            return true
        }

        // Pixel Play Credit Card UPI alert:
        // "A transaction of Rs. X was made using your HDFC Bank Pixel Play Credit Card at <vpa> via UPI …"
        return PIXEL_PLAY_UPI_PATTERN.containsMatchIn(lowerMessage)
    }

    // ==========================================
    // E-Mandate / Subscription Logic
    // ==========================================

    /**
     * Parses E-Mandate subscription information from HDFC messages.
     */
    fun parseEMandateSubscription(message: String): EMandateInfo? {
        if (!isEMandateNotification(message)) {
            return null
        }

        // Extract amount - patterns like "Rs.1050.00", "INR 59.00"
        val amountPatterns = listOf(
            Regex("""Rs\.?\s*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""INR\s*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        )

        var amount: BigDecimal? = null
        for (pattern in amountPatterns) {
            pattern.find(message)?.let { match ->
                val amountStr = match.groupValues[1].replace(",", "")
                amount = try {
                    BigDecimal(amountStr)
                } catch (e: NumberFormatException) {
                    null
                }
            }
            if (amount != null) break
        }

        if (amount == null) return null

        // Extract merchant
        var merchant = "Unknown Subscription"
        val merchantPatterns = listOf(
            Regex("""towards\s+([^.\n]+?)(?:\s+from|\s+A/c|\s+UMRN|\s+ID:|\s+Alert:|\s*\.|$)""", RegexOption.IGNORE_CASE),
            Regex("""for\s+([^.\n]+?)(?:\s+mandate|\s+will\s+be|\s+ID:|\s+Act:|\s*\.|$)""", RegexOption.IGNORE_CASE),
            Regex("""Info:\s*([^.\n]+?)(?:\s*$)""", RegexOption.IGNORE_CASE),
            Regex("""To\s+([^.\n]+?)(?:\s+UPI|,|$)""", RegexOption.IGNORE_CASE)
        )

        for (pattern in merchantPatterns) {
            pattern.find(message)?.let { match ->
                val m = cleanMerchantName(match.groupValues[1].trim())
                if (isValidMerchantName(m) && m.length > 2) {
                    merchant = m
                }
            }
            if (merchant != "Unknown Subscription") break
        }

        // Extract next deduction date
        val datePatterns = listOf(
            Regex("""on\s+(\d{2}-\w{3}-\d{2,4})""", RegexOption.IGNORE_CASE),
            Regex("""date[:\s]+(\d{2}/\d{2}/\d{2,4})""", RegexOption.IGNORE_CASE),
            Regex("""(\d{2}-\d{2}-\d{4})""", RegexOption.IGNORE_CASE),
            Regex("""(\d{2}/\d{2}/\d{2,4})""", RegexOption.IGNORE_CASE)
        )

        var nextDeductionDate: String? = null
        for (pattern in datePatterns) {
            pattern.find(message)?.let { match ->
                nextDeductionDate = match.groupValues[1]
            }
            if (nextDeductionDate != null) break
        }

        // Extract UMN (Unique Mandate Number)
        val umnPatterns = listOf(
            Regex("""UMN[:\s]+([^.\s]+)""", RegexOption.IGNORE_CASE),
            Regex("""UMRN[:\s]+([^.\s]+)""", RegexOption.IGNORE_CASE)
        )
        var umn: String? = null
        for (pattern in umnPatterns) {
            pattern.find(message)?.let { match ->
                umn = match.groupValues[1]
            }
            if (umn != null) break
        }

        return EMandateInfo(
            amount = amount!!,
            nextDeductionDate = nextDeductionDate,
            merchant = merchant,
            umn = umn,
            accountLast4 = extractAccountLast4(message)
        )
    }

    /**
     * Parses future debit notification from HDFC messages.
     * These are alerts for upcoming subscription charges.
     */
    fun parseFutureDebit(message: String): EMandateInfo? {
        if (!isFutureDebitNotification(message)) {
            return null
        }

        // Extract amount
        val amountPatterns = listOf(
            Regex("""Rs\.?\s*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""INR\s*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        )

        var amount: BigDecimal? = null
        for (pattern in amountPatterns) {
            pattern.find(message)?.let { match ->
                val amountStr = match.groupValues[1].replace(",", "")
                amount = try {
                    BigDecimal(amountStr)
                } catch (e: NumberFormatException) {
                    null
                }
            }
            if (amount != null) break
        }

        if (amount == null) return null

        // Extract merchant
        var merchant = "Unknown Subscription"
        val merchantPatterns = listOf(
            Regex("""for\s+([^.\n]+?)(?:\s+mandate|\s+will\s+be|\s+ID:|\s+Act:|\s*\.|$)""", RegexOption.IGNORE_CASE),
            Regex("""towards\s+([^.\n]+?)(?:\s+from|\s+A/c|\s+UMRN|\s+ID:|\s*\.|$)""", RegexOption.IGNORE_CASE)
        )

        for (pattern in merchantPatterns) {
            pattern.find(message)?.let { match ->
                val m = cleanMerchantName(match.groupValues[1].trim())
                if (isValidMerchantName(m) && m.length > 2) {
                    merchant = m
                }
            }
            if (merchant != "Unknown Subscription") break
        }

        // Extract next deduction date
        val datePatterns = listOf(
            Regex("""on\s+(\d{2}-\w{3}-\d{2,4})""", RegexOption.IGNORE_CASE),
            Regex("""on\s+(\d{2}/\d{2}/\d{2,4})""", RegexOption.IGNORE_CASE),
            Regex("""(\d{2}-\d{2}-\d{4})""", RegexOption.IGNORE_CASE)
        )

        var nextDeductionDate: String? = null
        for (pattern in datePatterns) {
            pattern.find(message)?.let { match ->
                nextDeductionDate = match.groupValues[1]
            }
            if (nextDeductionDate != null) break
        }

        return EMandateInfo(
            amount = amount!!,
            nextDeductionDate = nextDeductionDate,
            merchant = merchant,
            umn = null,
            accountLast4 = extractAccountLast4(message)
        )
    }

    /**
     * E-Mandate information for HDFC Bank
     */
    data class EMandateInfo(
        override val amount: BigDecimal,
        override val nextDeductionDate: String?,
        override val merchant: String,
        override val umn: String?,
        override val accountLast4: String? = null
    ) : MandateInfo {
        override val dateFormat = "dd/MM/yy"
    }

    private companion object {
        val REVERSAL_BY_MERCHANT = Regex("""\bBy\s+(.+?)(?:\s{2,}|\s+On\s)""", RegexOption.IGNORE_CASE)
        val CARD_SPEND_ON_DATE = Regex("""\s+On\s+\d""", RegexOption.IGNORE_CASE)
        val TXN_AT_MERCHANT = Regex("""At\s+(.+?)\s*(?:by\s+UPI|on\s+\d|$)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val ATM_LOCATION = Regex("""At\s+\+?([^O]+?)\s+On""", RegexOption.IGNORE_CASE)
        val BLOCK_CC_AT_MERCHANT = Regex("""at\s+([^@\s]+(?:@[^\s]+)?(?:\s+[^\s]+)?)(?:\s+by\s+|\s+via\s+UPI\b|\s+on\s+|$)""", RegexOption.IGNORE_CASE)

        // Pixel Play Credit Card UPI alert: "A transaction of Rs. X was made using
        // your HDFC Bank Pixel Play Credit Card at <vpa> via UPI …"
        val PIXEL_PLAY_UPI_PATTERN = Regex(
            """\bwas made using your\b.*\bcredit card\b.*\bvia upi\b""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val NETBANKING_MERCHANT = Regex("""to\s+(.+?)\s+via\s+HDFC\s+Bank\s+NetBanking""", RegexOption.IGNORE_CASE)
        val FUND_TRANSFER_PAYER = Regex("""\bfor\s+FT-\s*\S+\s+-\s+(.+?)(?:\s+DSCNB)?(?:\s+A/C)?\s*-?\s*\.\s*Avl""", RegexOption.IGNORE_CASE)
        val NEFT_CREDIT_MERCHANT = Regex("""(?:NEFT|RTGS)\s+Cr-[A-Z]{4}0[A-Z0-9]{6}-([^-]+)""", RegexOption.IGNORE_CASE)
        val FROM_VPA_USERNAME = Regex("""from\s+VPA\s*([^@\s]+)@[^\s]+\s*\(UPI\s+\d+\)""", RegexOption.IGNORE_CASE)
        val TOWARDS_MERCHANT = Regex("""towards\s+([^\n]+?)(?:\s+UMRN|\s+ID:|\s+Alert:|$)""", RegexOption.IGNORE_CASE)
        val FOR_COLON_MERCHANT = Regex("""For:\s+([^\n]+?)(?:\s+From|\s+Via|$)""", RegexOption.IGNORE_CASE)
        val FOR_MERCHANT = Regex("""for\s+([^\n]+?)(?:\s+mandate|\s+will\s+be|\s+ID:|\s+Act:|$)""", RegexOption.IGNORE_CASE)
        val BLOCK_CC_INSTRUCTION = Regex("""\bblock\s?p?cc\b""")
        val CARD_X_LAST4 = Regex("""Card\s+x(\d{4})""", RegexOption.IGNORE_CASE)
        // Alert emails: "account ending in 1234", "reference number is 100000000002"
        val ACCOUNT_ENDING_LAST4 = Regex("""account\s+ending\s+(?:in\s+)?(?:XX)?(\d{4})\b""", RegexOption.IGNORE_CASE)
        val REFERENCE_NUMBER_IS = Regex("""reference\s+number\s+is\s+(\d{9,16})""", RegexOption.IGNORE_CASE)
        val PLAIN_CARD_LAST4 = Regex("""HDFC\s+Bank\s+(?:Credit|Debit)\s+Card\s+(\d{4})\b""", RegexOption.IGNORE_CASE)
        val BLOCK_CARD_LAST4 = Regex("""BLOCK\s*(?:DC|P?CC)\s+(\d{4})\b""", RegexOption.IGNORE_CASE)
        val HDFC_BANK_ACCOUNT_MASK = Regex("""HDFC\s+Bank\s+([X\*]+\d{3,6})""", RegexOption.IGNORE_CASE)
        val UPI_CREDIT_EMAIL_SENDER = Regex("""\bSender\s*:\s*([^(\n]+?)\s*\(\s*VPA\b""", RegexOption.IGNORE_CASE)
        val BALANCE_AS_OF = Regex("""balance\b.*?\bas\s+o[fn]\s+(\d{1,2})-([A-Za-z]{3})-(\d{2})\b""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        val AVL_BAL_INR = Regex("""Avl\s+bal:?\s*INR\s*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        // "Available Balance: INR 1,234.56", and the daily balance email's "available balance in your account ending XX1234 is Rs. INR 1,234.56"
        val AVAILABLE_BAL_INR = Regex("""Available\s+Balance(?:\s+in\s+your\s+account\s+ending\s+\w+\s+is)?:?\s*(?:Rs\.?\s*)?INR\s*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        val BAL_RS = Regex("""Bal\s+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
    }
}
