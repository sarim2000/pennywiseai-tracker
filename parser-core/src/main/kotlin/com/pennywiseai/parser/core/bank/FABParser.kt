package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.CompiledPatterns
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for First Abu Dhabi Bank (FAB) - UAE's largest bank
 * Handles AED currency transactions and global currencies for international transactions
 * This class is designed to be inheritable by other UAE bank parsers like ADCB
 */
open class FABParser : UAEBankParser() {

    override fun getBankName() = "First Abu Dhabi Bank"

    // Currency extraction is now handled by UAEBankParser to default to AED
    // Specific currency extraction from message body is also in base class

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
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

        // Extract currency from message or use default AED
        val currency = extractCurrency(smsBody) ?: "AED"

        // On a credit-card purchase "Available Balance" is the remaining limit, not what the
        // card owes, so it goes to creditLimit / reportedAvailableCredit, never balance (#1706).
        val cardPurchase = type == TransactionType.CREDIT && CREDIT_CARD_PURCHASE.containsMatchIn(smsBody)
        val cardAvailable = if (cardPurchase) labeledCardAvailability(smsBody, AVAILABLE_BALANCE_LABEL, "AED") else null

        // Extract available limit for credit card transactions
        // creditLimit carries no currency and is read in the card's own (AED): a purchase in
        // another currency reports the figure through reportedAvailableCredit only.
        val availableLimit = when {
            type != TransactionType.CREDIT -> null
            cardPurchase && currency != "AED" -> null
            else -> cardAvailable?.amount ?: extractAvailableLimit(smsBody)
        }

        val (fromAccount, toAccount) = if (type == TransactionType.TRANSFER) {
            extractTransferAccounts(smsBody)
        } else {
            Pair(null, null)
        }

        return ParsedTransaction(
            amount = amount,
            type = type,
            merchant = extractMerchant(smsBody, sender),
            reference = extractReference(smsBody),
            accountLast4 = extractAccountLast4(smsBody),
            balance = if (cardPurchase) null else extractBalance(smsBody),
            creditLimit = availableLimit,  // The app stores total = available + outstanding
            smsBody = smsBody,
            sender = sender,
            timestamp = timestamp,
            bankName = getBankName(),
            isFromCard = containsCardPurchase(smsBody),
            currency = currency,
            fromAccount = fromAccount,
            toAccount = toAccount,
            reportedAvailableCredit = cardAvailable
        )
    }

    override fun canHandle(sender: String): Boolean {
        val upperSender = sender.uppercase()
        return upperSender == "FAB" ||
            upperSender.contains("FABBANK") ||
            upperSender.contains("ADFAB") ||
            // DLT patterns for UAE might be different
            upperSender.matches(DLT_SENDER)
    }

    override fun extractAmount(message: String): BigDecimal? {
        // FAB patterns: Support global currencies - "AED 8.00", "THB ###.##", "USD 10.00", etc.
        for (pattern in AMOUNT_PATTERNS) {
            pattern.find(message)?.let { match ->
                val currencyCode = match.groupValues[1].uppercase()
                var amountStr = match.groupValues[2].replace(",", "")

                // Handle asterisks as placeholders - replace with 0s or treat as missing amount
                if (amountStr.contains("*")) {
                    // If it's a pattern like *0.00 or *50.00, extract the numeric part
                    if (amountStr.matches(MASKED_LEADING_ASTERISK)) {
                        amountStr = amountStr.substring(1) // Remove the asterisk
                    } else if (amountStr.matches(MASKED_WHOLE_PART)) {
                        // If it's all asterisks before decimal, treat as 0
                        amountStr = "0" + amountStr.substring(amountStr.indexOf('.'))
                    } else {
                        // Try to extract any numeric pattern from the asterisk string
                        val numericMatch = MASKED_NUMERIC_PART.find(amountStr)
                        if (numericMatch != null) {
                            amountStr = numericMatch.value
                        } else {
                            // If it's all asterisks or other patterns, return null to let base class handle it
                            return super.extractAmount(message)
                        }
                    }
                }

                return try {
                    BigDecimal(amountStr)
                } catch (e: NumberFormatException) {
                    null
                }
            }
        }

        return super.extractAmount(message)
    }

    override fun extractMerchant(message: String, sender: String): String? {
        // Pattern 1: Credit/Debit card - merchant extraction for both single-line and multi-line formats
        if (containsCardPurchase(message)) {
            // First try single-line format: Card Purchase with inline merchant after amount
            val singleLinePattern = Regex(
                """(?:Credit|Debit)\s+Card\s+Purchase\s+Card\s+No\s+[X\d]+\s+[A-Z]{3}\s+[\d,.]+\s+([^0-9]+?)(?:\s+\d{2}/\d{2}/\d{2})""",
                RegexOption.IGNORE_CASE
            )
            singleLinePattern.find(message)?.let { match ->
                val merchant = match.groupValues[1].trim()
                if (merchant.isNotEmpty()) {
                    // Remove asterisks from merchant name
                    val cleanedMerchant = merchant.replace("*", "").trim()
                    return cleanMerchantName(cleanedMerchant)
                }
            }

            // Then try multi-line format
            val lines = message.split("\n")

            // Find the line with currency amount (AED, THB, USD, etc.)
            val currencyLineIndex = lines.indexOfFirst {
                it.matches(
                    Regex(
                        ".*${CompiledPatterns.Currency.ISO_CODE.pattern}\\s+[0-9,]+(?:\\.\\d{2})?.*",
                        RegexOption.IGNORE_CASE
                    )
                )
            }
            if (currencyLineIndex != -1 && currencyLineIndex + 1 < lines.size) {
                val merchantLine = lines[currencyLineIndex + 1].trim()
                // Clean up asterisks but keep the text
                val cleanedMerchant = merchantLine.replace("*", "").trim()
                if (cleanedMerchant.isNotEmpty() && !cleanedMerchant.contains("/")) {
                    return cleanMerchantName(cleanedMerchant)
                }
            }

            // Fallback: Look for merchant after card line (for specific FAB format)
            // Format: "Card XXXX2865" -> next line "THB 283.00" -> next line "WWW.GRAB.COM..."
            val cardPattern = Regex("""Card\s+[X\*]+(\d{4})""", RegexOption.IGNORE_CASE)
            val cardMatch = cardPattern.find(message)
            if (cardMatch != null) {
                val cardLineIndex = lines.indexOfFirst { it.contains(cardMatch.value) }
                if (cardLineIndex != -1 && cardLineIndex + 2 < lines.size) {
                    val merchantLine = lines[cardLineIndex + 2].trim()
                    if (merchantLine.isNotEmpty() &&
                        !merchantLine.contains("Available Balance") &&
                        !merchantLine.matches(Regex("""\d{2}/\d{2}/\d{2}\s+\d{2}:\d{2}"""))
                    ) {
                        // Remove asterisks from merchant name
                        val cleanedMerchant = merchantLine.replace("*", "").trim()
                        return cleanMerchantName(cleanedMerchant)
                    }
                }
            }

            // Fallback: Look for merchant pattern directly (website names, etc.)
            val merchantPattern =
                Regex("""([A-Z]+\.(?:COM|NET|ORG|IN)[^\n]*)""", RegexOption.IGNORE_CASE)
            merchantPattern.find(message)?.let { match ->
                val merchant = match.groupValues[1].trim()
                if (merchant.isNotEmpty()) {
                    // Remove asterisks from merchant name
                    val cleanedMerchant = merchant.replace("*", "").trim()
                    return cleanMerchantName(cleanedMerchant)
                }
            }
        }

// Pattern 2: Payment instructions and funds transfer - extract recipient account
        if (message.contains("payment instructions", ignoreCase = true) ||
            message.contains("funds transfer request", ignoreCase = true)
        ) {
            // For funds transfer messages, use the same logic as extractTransferAccounts to ensure consistency
            if (message.contains("funds transfer request", ignoreCase = true)) {
                return formatTransferMerchant(extractTransferAccounts(message))
            }

            // Pattern: Extract anything after "to" for payment instructions
            val toPattern = Regex("""to\s+([^\s]+)""", RegexOption.IGNORE_CASE)

            toPattern.find(message)?.let { match ->
                val recipient = match.groupValues[1]

                // If it contains asterisks (masked format), extract last visible digits
                if (recipient.contains("*")) {
                    val visibleDigits = recipient.filter { it.isDigit() }
                    if (visibleDigits.isNotEmpty()) {
                        // Take last 4 digits if available, otherwise all
                        val displayDigits = if (visibleDigits.length >= 4) {
                            visibleDigits.takeLast(4)
                        } else {
                            visibleDigits
                        }
                        return "Transfer to $displayDigits"
                    }
                }

                // For unmasked accounts, take last 4 digits
                val digits = recipient.filter { it.isDigit() || it == 'X' }
                if (digits.isNotEmpty()) {
                    return "Transfer to ${digits.takeLast(4)}"
                }
            }
        }

        if (message.contains("has been credited to your fab account", ignoreCase = true) &&
            !message.contains("unsuccessful transaction", ignoreCase = true)
        ) {
            return "Account Credited"
        }

        // Patterns for specific transaction types that act as merchants
        val transactionTypeMerchants = mapOf(
            "ATM Cash withdrawal" to "ATM Withdrawal",
            "Inward Remittance" to "Inward Remittance",
            "Outward Remittance" to "Outward Remittance",
            "Cash Deposit" to "Cash Deposit",
            "Cheque Credited" to "Cheque Credited",
            "Cheque Returned" to "Cheque Returned",
            "Cash withdrawal" to "Cash Withdrawal",
            "unsuccessful transaction" to "Refund" // unsuccessful transaction of AED xx.xx has been credited to your account XXXX ,this only happens during a refund of a failed transaction
        )

        for ((keyword, merchantName) in transactionTypeMerchants) {
            if (message.contains(keyword, ignoreCase = true)) {
                return merchantName
            }
        }

        return super.extractMerchant(message, sender)
    }

    override fun extractAccountLast4(message: String): String? {
        // For funds transfer messages, extract the source account (from account)
        if (message.contains("funds transfer request", ignoreCase = true)) {
            val (fromAccount, _) = extractTransferAccounts(message)
            if (fromAccount != null) {
                return fromAccount
            }
        }

        // Use standard account extraction for non-transfer transactions
        return extractStandardAccountLast4(message)
    }

    override fun extractBalance(message: String): BigDecimal? {
        // Pattern: "Available Balance [CURRENCY] **30.16" or "Available Balance AED ***0.00"
        val balancePattern = Regex(
            """(?:Available|available)\s+[Bb]alance\s+(?:is\s+)?(${CompiledPatterns.Currency.ISO_CODE.pattern})\s*\*{0,}([0-9*,]+(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        balancePattern.find(message)?.let { match ->
            var balanceStr = match.groupValues[2].replace(",", "")

            // Handle masked balances like ***0.00
            if (balanceStr.contains("*")) {
                if (balanceStr.matches(Regex("""\*+\d+(?:\.\d{2})?"""))) {
                    // Pattern like ***0.00 - extract the numeric part
                    val numericPart = balanceStr.replace("*", "")
                    balanceStr = numericPart
                } else if (balanceStr.matches(Regex("""\*+\.\d{2}"""))) {
                    // Pattern like ***.00 - treat as 0
                    balanceStr = "0" + balanceStr.substring(balanceStr.indexOf('.'))
                } else {
                    // Other masked patterns - return null
                    return null
                }
            }

            return try {
                BigDecimal(balanceStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        return super.extractBalance(message)
    }

    override fun extractReference(message: String): String? {
        // Look for date/time as reference (23/09/25 16:17)
        val dateTimePattern = Regex("""(\d{2}/\d{2}/\d{2}\s+\d{2}:\d{2})""")
        dateTimePattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Value Date for remittances
        val valueDatePattern =
            Regex("""Value\s+Date\s+(\d{2}/\d{2}/\d{4})""", RegexOption.IGNORE_CASE)
        valueDatePattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        return super.extractReference(message)
    }

    // Added public getter for test case
    fun shouldParseTransactionMessage(message: String): Boolean {
        return isTransactionMessage(message)
    }

    // Format transfer merchant information based on extracted accounts
    private fun formatTransferMerchant(accounts: Pair<String?, String?>): String {
        val (fromAccount, toAccount) = accounts

        if (fromAccount != null && toAccount != null) {
            val fromLastThree = fromAccount.takeLast(3)
            val toLastThree = toAccount.takeLast(3)
            return "Transfer: $fromLastThree → $toLastThree"
        } else if (fromAccount != null) {
            val fromLastThree = fromAccount.takeLast(3)
            return "Transfer from $fromLastThree"
        } else if (toAccount != null) {
            val toLastThree = toAccount.takeLast(3)
            return "Transfer to $toLastThree"
        }

        return "Transfer"
    }

    // Extract standard account patterns (for non-transfer transactions)
    private fun extractStandardAccountLast4(message: String): String? {
        val patterns = listOf(
            Regex("""Card\s+No\s+([X\d]+)""", RegexOption.IGNORE_CASE),
            Regex("""Account\s+([X\d*]+)""", RegexOption.IGNORE_CASE)
        )

        for (pattern in patterns) {
            pattern.find(message)?.let { match ->
                return extractLast4Digits(match.groupValues[1])
            }
        }

        return null
    }

    // Extract from and to accounts for transfer transactions
    private fun extractTransferAccounts(message: String): Pair<String?, String?> {
        val fromPatterns = listOf(
            Regex("""from\s+account\s+([X\d]{4,})""", RegexOption.IGNORE_CASE),
            Regex("""from\s+account/card\s+([X\d]{4,})""", RegexOption.IGNORE_CASE),
            Regex("""from your account/card\s+([X\d]{4,})""", RegexOption.IGNORE_CASE),
            Regex("""from\s+([X\d]{4,})\s+to\s+account""", RegexOption.IGNORE_CASE)
        )

        val toPatterns = listOf(
            Regex("""to\s+account\s+([X\d]{4,})""", RegexOption.IGNORE_CASE),
            Regex("""to\s+IBAN/Account/Card\s+([X\d]{4,})""", RegexOption.IGNORE_CASE),
            Regex(
                """to\s+IBAN/Account/Card\s+([X\d]{4,})\s+has been processed successfully from""",
                RegexOption.IGNORE_CASE
            ),
            Regex("""to\s+([X\d]{4,})\s+from\s+account""", RegexOption.IGNORE_CASE)
        )

        val extractAccount = { patterns: List<Regex>, default: String? ->
            patterns.firstNotNullOfOrNull { pattern ->
                pattern.find(message)?.groupValues?.get(1)?.let { account ->
                    extractLast4Digits(account)
                }
            } ?: default
        }

        val fromAccount = extractAccount(fromPatterns, null)
        val toAccount = extractAccount(toPatterns, null)

        return Pair(fromAccount, toAccount)
    }

    override fun isTransactionMessage(message: String): Boolean {
        val lowerMessage = message.lowercase()

        // Skip administrative and non-transaction messages
        if (NON_TRANSACTION_KEYWORDS.any { it.containsMatchIn(lowerMessage) }) {
            return false
        }

        // Skip promotional messages
        if (lowerMessage.contains("bit.ly") ||
            lowerMessage.contains("conditions apply") ||
            lowerMessage.contains("instalments at 0% interest")
        ) {
            // But still process if it has transaction info
            if (!lowerMessage.contains("purchase") &&
                !lowerMessage.contains("payment instructions") &&
                !lowerMessage.contains("remittance")
            ) {
                return false
            }
        }

        // FAB specific transaction keywords - only actual completed transactions
        val fabTransactionKeywords = listOf(
            "credit card purchase",
            "debit card purchase",
            "inward remittance",
            "outward remittance",
            "atm cash withdrawal",
            "payment instructions",
            "has been processed",
            "has been credited to your fab account",
            "cash deposit",
            "cheque credited",
            "cheque returned"
        )

        // Special handling for funds transfer - only completed ones
        if (lowerMessage.contains("funds transfer request of")) {
            // Only allow if it's been processed (not pending)
            if (lowerMessage.contains("has been processed")) {
                return true
            }
        }

        if (fabTransactionKeywords.any { lowerMessage.contains(it) }) {
            return true
        }

        // Only check for these if they contain actual transaction amounts
        if ((lowerMessage.contains("credit") && !lowerMessage.contains("credit card")) ||
            lowerMessage.contains("debit") ||
            lowerMessage.contains("remittance") ||
            lowerMessage.contains("available balance")
        ) {
            // Only return true if there's a currency amount pattern
            val amountPattern = Regex("""${CompiledPatterns.Currency.ISO_CODE.pattern}\s+[0-9,]+(?:\.\d{2})?""", RegexOption.IGNORE_CASE)
            return amountPattern.containsMatchIn(message)
        }

        return super.isTransactionMessage(message)
    }

    private companion object {
        val NON_TRANSACTION_KEYWORDS = listOf(
            "declined due to insufficient balance",
            "transaction has been declined",
            "address update request",
            "statement request",
            "stamped statement",
            "cannot process your",
            "amazing rate",
            "request has been logged",
            "reference number",
            "beneficiary creation/modification request",
            "funds transfer request is under process",
            "has been resolved",
            "funds transfer request has failed",
            "card has been successfully activated",
            "temporarily blocked",
            "never share credit/debit card",
            "debit card.*replacement request",  // Card replacement requests
            "card will be ready for dispatch",  // Card delivery notifications
            "replacement request has been registered",  // Card replacement confirmations
            "otp",
            "activation",
            "thank you for activating",
            "do not disclose your otp",
            "atyourservice@bankfab.com",
            "has been blocked on"  // Email-only messages
        ).map { Regex(it, RegexOption.IGNORE_CASE) }

        val AMOUNT_PATTERNS = listOf(
            Regex("""funds transfer request of\s+(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""for\s+(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+\*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+([0-9*,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""Amount\s*(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+\*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""Amount\s*(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+([0-9*,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""payment.*?(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+\*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""payment.*?(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+([0-9*,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        )
        val MASKED_LEADING_ASTERISK = Regex("""\*\d+(?:\.\d{2})?""")
        val MASKED_WHOLE_PART = Regex("""\*+\.\d{2}""")
        val MASKED_NUMERIC_PART = Regex("""(\d+(?:\.\d{2})?)""")
        val DLT_SENDER = Regex("^[A-Z]{2}-FAB-[A-Z]$")
        val CREDIT_CARD_PURCHASE = Regex("""\bCredit\s+Card\s+Purchase\b""", RegexOption.IGNORE_CASE)
        val AVAILABLE_BALANCE_LABEL = Regex("""\bAvailable\s+Balance(?:\s+is)?\b""", RegexOption.IGNORE_CASE)
    }
}
