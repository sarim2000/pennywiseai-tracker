package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.MandateInfo
import com.pennywiseai.parser.core.ParsedAvailableCredit
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal
import java.text.Normalizer

/**
 * Parser for State Bank of India (SBI) SMS messages
 */
class SBIBankParser : BaseIndianBankParser() {

    override fun getBankName() = "State Bank of India"

    override fun canHandle(sender: String): Boolean {
        val normalizedSender = sender.uppercase()
        // Covers SBIINB, SBIUPI, SBICRD, ATMSBI, the SBI Cards RCS sender and the DLT headers
        return normalizedSender.contains("SBI")
    }

    // Check if this is a credit card message
    private fun isCreditCardMessage(sender: String, message: String): Boolean {
        val upperSender = sender.uppercase()
        return upperSender.contains("SBICRD") ||
            upperSender.contains("SBI CARDS") ||
            message.contains("Credit Card", ignoreCase = true)
    }

    // Extract credit card last 4 digits
    private fun extractCreditCardLast4(message: String): String? {
        // Pattern: "ending with 1234" or "ending 1234"
        val patterns = listOf(
            Regex("""ending\s+with\s+(\d{4})""", RegexOption.IGNORE_CASE),
            Regex("""ending\s+(\d{4})""", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            pattern.find(message)?.let { match ->
                return match.groupValues[1]
            }
        }
        return null
    }

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        // Normalize Unicode text (SBI Card uses Mathematical Sans-Serif characters in RCS)
        val unicodeBody = normalizeUnicodeText(smsBody)
        // Dash variants become "-" first: stripping them outright glued the
        // mobile mask to the payer's name, so a leading X was eaten as mask.
        val normalizedBody = unicodeBody.replace(DASH_VARIANTS, "-").replace(NON_ASCII, "")

        val parsed = super.parse(normalizedBody, sender, timestamp) ?: return null

        // Handle credit card messages
        if (isCreditCardMessage(sender, normalizedBody)) {
            // Extract credit card last 4 digits
            val cardLast4 = extractCreditCardLast4(normalizedBody) ?: parsed.accountLast4

            // Extract available limit for credit card messages
            val creditLimit = extractAvailableLimit(normalizedBody) ?: parsed.creditLimit

            // Determine transaction type based on message content
            val transactionType = when {
                // Payment TO credit card (reducing debt)
                normalizedBody.contains("payment of", ignoreCase = true) &&
                    normalizedBody.contains("credited to your SBI Credit Card", ignoreCase = true) -> {
                    TransactionType.INCOME  // Payment received by credit card
                }
                // Cashback received on credit card
                normalizedBody.contains("cashback of", ignoreCase = true) &&
                    normalizedBody.contains("received on your SBI Credit Card", ignoreCase = true) -> {
                    TransactionType.INCOME
                }
                // Credit card spending
                normalizedBody.contains("spent on", ignoreCase = true) ||
                    normalizedBody.contains("spent", ignoreCase = true) -> {
                    TransactionType.CREDIT  // Credit card expense
                }
                // Default for other credit card transactions
                else -> TransactionType.CREDIT
            }

            // Extract merchant for credit card transactions
            val merchant = when {
                normalizedBody.contains("via BBPS", ignoreCase = true) -> "BBPS Payment"
                else -> extractCreditCardMerchant(normalizedBody) ?: parsed.merchant
            }

            return parsed.copy(
                accountLast4 = cardLast4,
                type = transactionType,
                merchant = merchant ?: parsed.merchant,
                creditLimit = creditLimit,
                isFromCard = true,
                reportedAvailableCredit = if (transactionType == TransactionType.CREDIT && parsed.amount > BigDecimal.ZERO) {
                    reportedAvailability(unicodeBody)
                } else null
            )
        }

        return parsed
    }

    private fun normalizeUnicodeText(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKD)

    private fun reportedAvailability(message: String): ParsedAvailableCredit? {
        // The card-specific legacy parser also accepts payments and generic "Limit" values.
        // Require the verified purchase prefix and keep the original field's punctuation/currency.
        if (!VERIFIED_CARD_PURCHASE.containsMatchIn(message)) return null
        val label = REPORTED_LIMIT_LABEL.findAll(message).take(2).toList().singleOrNull() ?: return null
        val value = REPORTED_RUPEE_LIMIT.matchAt(message, label.range.last + 1) ?: return null
        return groupedCardAvailability(value.groupValues[1], "INR")
    }

    private fun extractCreditCardMerchant(message: String): String? {
        // Autopay debit: "Details: Merchant: MERCHANT SiHub ID: ..."
        MANDATE_DEBIT_MERCHANT.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern: "at MERCHANT on DD/MM/YY"
        val atPattern = Regex("""at\s+([A-Za-z0-9\s&._-]+?)\s+on\s+\d""", RegexOption.IGNORE_CASE)
        atPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }
        return null
    }

    override fun extractAvailableLimit(message: String): BigDecimal? {
        // Pattern: "available limit is Rs.1,235.00"
        val patterns = listOf(
            Regex(
                """available\s+limit\s+is\s+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""",
                RegexOption.IGNORE_CASE
            ),
            Regex(
                """Your\s+available\s+limit\s+is\s+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""",
                RegexOption.IGNORE_CASE
            )
        )

        for (pattern in patterns) {
            pattern.find(message)?.let { match ->
                val limitStr = match.groupValues[1].replace(",", "")
                return try {
                    BigDecimal(limitStr)
                } catch (e: NumberFormatException) {
                    null
                }
            }
        }

        return super.extractAvailableLimit(message)
    }

    override fun extractAmount(message: String): BigDecimal? {
        // Pattern for transaction number format: "transaction number 1234 for Rs.383.00"
        TXN_NUMBER_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern for credit card payment: "payment of Rs.1,644.55"
        PAYMENT_OF_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern for credit card spending: "Rs.259.00 spent"
        SPENT_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 0: A/C debited by 20.0 (UPI format)
        UPI_DEBITED_BY_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 0a: A/c credited by Rs.500 (UPI format)
        UPI_CREDITED_BY_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 1: Rs 500 debited
        RS_DEBITED_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 2: INR 500 debited
        INR_DEBITED_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 3: Rs 500 credited
        RS_CREDITED_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 4: INR 500 credited
        INR_CREDITED_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 5: withdrawn Rs 500
        WITHDRAWN_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 6: transferred Rs 500
        TRANSFERRED_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 7: UPI patterns - "paid to MERCHANT@upi Rs 500"
        UPI_PAID_TO_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 8: ATM withdrawal - "ATM withdrawal of Rs 500"
        ATM_WITHDRAWAL_AMOUNT.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 9: YONO Cash withdrawal - "Yono Cash Rs 3000 w/d@SBI ATM"
        YONO_CASH_AMOUNT.find(message)?.let { match ->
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

    override fun extractTransactionType(message: String): TransactionType? {
        val lowerMessage = message.lowercase()

        // SBI-specific patterns
        return when {
            lowerMessage.contains("withdrawn") -> TransactionType.EXPENSE
            lowerMessage.contains("transferred") -> TransactionType.EXPENSE
            lowerMessage.contains("paid to") -> TransactionType.EXPENSE
            lowerMessage.contains("atm withdrawal") -> TransactionType.EXPENSE
            lowerMessage.contains("by sbi debit card") -> TransactionType.EXPENSE

            // Fall back to base class for common patterns
            else -> super.extractTransactionType(message)
        }
    }

    override fun extractMerchant(message: String, sender: String): String? {
        // A benefit paid by the government names no payer: "DBT/Govt. payment of Rs. 2,000.00 credited …"
        if (message.contains("DBT/Govt. payment", ignoreCase = true)) return "Government payment"

        // Pattern for "done at <location>": "done at -string of number redacted- on"
        val doneAtPattern =
            Regex("""done\s+at\s+([^.\n]+?)(?:\s+on\s+|$)""", RegexOption.IGNORE_CASE)
        doneAtPattern.find(message)?.let { match ->
            val location = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(location)) {
                return location
            }
        }

        // IMPS credit from a person: the payer follows the linked mobile
        // number - "by a/c linked to mobile XXXXXXXXXX-NAME (IMPS Ref no ...)".
        // Without this the base "to ..." pattern read "mobile ...-NAME (IMPS".
        // Captured up to the "(" of the IMPS metadata (not every period), so a
        // dotted name like "SAMPLE Q. USER" stays whole. parse() normalizes
        // dash variants to "-" first; the separator stays optional for the
        // separator-free form the bank sometimes sends.
        val linkedMobilePattern = Regex(
            """linked\s+to\s+mobile\s+[X*\d]+\s*[-–]?\s*([^(\n]+)""",
            RegexOption.IGNORE_CASE
        )
        linkedMobilePattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim().trimEnd('.', ',', ';', '-'))
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 0: trf to Merchant (UPI format)
        val trfPattern =
            Regex("""trf\s+to\s+([^.\n]+?)(?:\s+Ref|\s+ref|$)""", RegexOption.IGNORE_CASE)
        trfPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 0a: transfer from Sender (credit format)
        val transferFromPattern =
            Regex("""transfer\s+from\s+([^.\n]+?)(?:\s+Ref|\s+ref|$)""", RegexOption.IGNORE_CASE)
        transferFromPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 1: paid to MERCHANT@upi
        val upiMerchantPattern = Regex("""paid\s+to\s+([\w.-]+)@[\w]+""", RegexOption.IGNORE_CASE)
        upiMerchantPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1])
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Pattern 2: YONO Cash ATM - "w/d@SBI ATM S1NW000093009"
        val yonoAtmPattern = Regex("""w/d@SBI\s+ATM\s+([A-Z0-9]+)""", RegexOption.IGNORE_CASE)
        yonoAtmPattern.find(message)?.let { match ->
            val atmId = match.groupValues[1]
            return "YONO Cash ATM - $atmId"
        }

        // Pattern 2a: Regular ATM location
        val atmPattern = Regex(
            """ATM\s+(?:withdrawal\s+)?(?:at\s+)?([^.\n]+?)(?:\s+on|\s+Avl)""",
            RegexOption.IGNORE_CASE
        )
        atmPattern.find(message)?.let { match ->
            val location = cleanMerchantName(match.groupValues[1])
            if (isValidMerchantName(location)) {
                return "ATM - $location"
            }
        }

        // Pattern 3: NEFT/IMPS/RTGS with beneficiary
        val neftPattern = Regex(
            """(?:NEFT|IMPS|RTGS)[^:]*:\s*([^.\n]+?)(?:\s+Ref|\s+on|$)""",
            RegexOption.IGNORE_CASE
        )
        neftPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1])
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Fall back to base class patterns
        return super.extractMerchant(message, sender)
    }

    override fun extractAccountLast4(message: String): String? {
        super.extractAccountLast4(message)?.let { return it }
        // Pattern for debit card: "by SBI Debit Card <last4>"
        val debitCardPattern =
            Regex("""by\s+SBI\s+Debit\s+Card\s+([\w\-]+)""", RegexOption.IGNORE_CASE)
        debitCardPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // "credited to your Acc No. XXXXX861309"
        Regex("""\bAcc\s+No\.?\s*([X*\d]*\d{4})(?![X*\d])""", RegexOption.IGNORE_CASE).find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // Pattern 1: A/c XNNNN or A/c XXNNNN
        val pattern1 = Regex("""A/c\s+([X*\d]+)""", RegexOption.IGNORE_CASE)
        pattern1.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // Pattern 2: from A/c ending 1234
        val pattern2 = Regex("""A/c\s+ending\s+(\d{4})""", RegexOption.IGNORE_CASE)
        pattern2.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Pattern 3: a/c no. XX1234
        val pattern3 = Regex("""a/c\s+no\.?\s+([X*\d]+)""", RegexOption.IGNORE_CASE)
        pattern3.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        return null
    }

    override fun extractBalance(message: String): BigDecimal? {
        // Pattern for updated balance: "Your updated available balance is Rs.999999999"
        val updatedBalancePattern = Regex(
            """Your\s+updated\s+available\s+balance\s+is\s+Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        updatedBalancePattern.find(message)?.let { match ->
            val balanceStr = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(balanceStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 1: Avl Bal Rs 1000.00
        val pattern1 =
            Regex("""Avl\s+Bal\s+Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        pattern1.find(message)?.let { match ->
            val balanceStr = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(balanceStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 2: Available Balance: Rs 1000
        val pattern2 = Regex(
            """Available\s+Balance:?\s+Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        pattern2.find(message)?.let { match ->
            val balanceStr = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(balanceStr)
            } catch (e: NumberFormatException) {
                null
            }
        }

        // Pattern 3: Bal: Rs 1000
        val pattern3 =
            Regex("""Bal:?\s+Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        pattern3.find(message)?.let { match ->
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
        // Pattern for transaction number: "transaction number <alphanumeric>"
        val transactionNumberPattern =
            Regex("""transaction\s+number\s+([\w\-]+)""", RegexOption.IGNORE_CASE)
        transactionNumberPattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Pattern 1: Ref No 123456789
        val pattern1 = Regex("""Ref\s+No\.?\s*(\w+)""", RegexOption.IGNORE_CASE)
        pattern1.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Pattern 2: Txn# 123456
        val pattern2 = Regex("""Txn#\s*(\w+)""", RegexOption.IGNORE_CASE)
        pattern2.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Pattern 3: transaction ID 123456
        val pattern3 = Regex("""transaction\s+ID:?\s*(\w+)""", RegexOption.IGNORE_CASE)
        pattern3.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Fall back to base class
        return super.extractReference(message)
    }

    override fun isTransactionMessage(message: String): Boolean {
        // Normalize Unicode first (SBI Card uses Math Sans-Serif characters)
        val normalizedMessage = normalizeUnicodeText(message).replace(NON_ASCII, "")
        val lowerMessage = normalizedMessage.lowercase()

        // Skip e-statement notifications
        if (lowerMessage.contains("e-statement of sbi credit card")) {
            return false
        }

        // Skip future/pending transactions
        if (lowerMessage.contains("is due for")) {
            return false
        }

        // Skip SBI Card "Bill Pay Alert" / "Fetch and Pay" reminders: a biller's
        // bill is due, no money has moved yet (#1255).
        if (lowerMessage.contains("bill pay alert") || lowerMessage.contains("fetch and pay bill")) {
            return false
        }

        // Skip credit card application status messages
        if (lowerMessage.contains("sbi card application") ||
            lowerMessage.contains("process your app.no") ||
            lowerMessage.contains("track your application status")
        ) {
            return false
        }

        // Skip NEFT delivery confirmations for an OUTGOING transfer:
        // "Your NEFT of Rs X with UTR ... credited to Beneficiary AC NO. XXxxxx
        // at <IFSC> on <date>". The money left on the account's own debit SMS;
        // this one only reports that it reached the beneficiary, and reading the
        // word "credited" booked it as income. Same reasoning as Federal Bank's
        // outgoing-confirmation skip (#547).
        if (lowerMessage.contains("credited to beneficiary")) {
            return false
        }

        // Skip staff-facing alerts ("… credited in CA no. … Please Contact customer to
        // explore possibility of retention of funds"): sent to branch staff, not the payee.
        if (lowerMessage.contains("retention of funds")) {
            return false
        }

        // Skip failed payments: "Txn of Rs X for … is FAILED. If debited it will be refunded".
        // The "debited" is only a condition; a real debit has its own SMS.
        if (FAILED_TXN.containsMatchIn(lowerMessage)) {
            return false
        }

        // Skip UPI-Mandate creation notifications
        if (isEMandateNotification(normalizedMessage) || isUPIMandateNotification(normalizedMessage)) {
            return false
        }

        // SBI Debit Card transactions
        if (lowerMessage.contains("by sbi debit card")) {
            return true
        }

        // SBI Credit Card autopay debit (isEMandateNotification lets it through)
        if (isMandateDebit(normalizedMessage)) {
            return true
        }

        // SBI Credit Card spending
        if (lowerMessage.contains("spent") && lowerMessage.contains("credit card")) {
            return true
        }

        // Fall back to base class for other checks
        return super.isTransactionMessage(normalizedMessage)
    }

    // ==========================================
    // UPI-Mandate / Subscription Logic
    // ==========================================

    /**
     * A completed autopay charge: "Rs.X has been debited to your SBI Credit Card
     * XX1234 against recurring e-mandate ...". It names an e-mandate like the
     * setup notices do, but the money has already moved.
     */
    private fun isMandateDebit(message: String): Boolean = MANDATE_DEBIT.containsMatchIn(message)

    override fun isEMandateNotification(message: String): Boolean = !isMandateDebit(message) && super.isEMandateNotification(message)

    /**
     * Checks if this is a UPI-Mandate notification (not a transaction).
     * SBI sends specific UPI-Mandate messages for recurring payments.
     */
    fun isUPIMandateNotification(message: String): Boolean {
        val lowerMessage = message.lowercase()
        return lowerMessage.contains("upi-mandate") ||
            lowerMessage.contains("upi mandate") ||
            (lowerMessage.contains("mandate") && lowerMessage.contains("created") && lowerMessage.contains("upi"))
    }

    /**
     * Parses UPI-Mandate subscription information from SBI messages.
     */
    fun parseUPIMandateSubscription(message: String): UPIMandateInfo? {
        if (!isUPIMandateNotification(message) && !isEMandateNotification(message)) {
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
            Regex("""for\s+([^.\n]+?)(?:\s+ID:|\s+Act:|\s*\.|$)""", RegexOption.IGNORE_CASE),
            Regex("""mandate\s+created\s+for\s+([^.\n]+?)(?:\s+UMN|\s+of|\s*\.|$)""", RegexOption.IGNORE_CASE)
        )

        for (pattern in merchantPatterns) {
            pattern.find(message)?.let { match ->
                val m = cleanMerchantName(match.groupValues[1].trim())
                if (isValidMerchantName(m)) {
                    merchant = m
                }
            }
            if (merchant != "Unknown Subscription") break
        }

        // Extract next deduction date
        val datePatterns = listOf(
            Regex("""on\s+(\d{2}-\w{3}-\d{2,4})""", RegexOption.IGNORE_CASE),
            Regex("""date[:\s]+(\d{2}/\d{2}/\d{2,4})""", RegexOption.IGNORE_CASE),
            Regex("""(\d{2}-\d{2}-\d{4})""", RegexOption.IGNORE_CASE)
        )

        var nextDeductionDate: String? = null
        for (pattern in datePatterns) {
            pattern.find(message)?.let { match ->
                nextDeductionDate = match.groupValues[1]
            }
            if (nextDeductionDate != null) break
        }

        // Extract UMN (Unique Mandate Number)
        val umnPattern = Regex("""UMN[:\s]+([^.\s]+)""", RegexOption.IGNORE_CASE)
        val umn = umnPattern.find(message)?.groupValues?.get(1)

        return UPIMandateInfo(
            amount = amount!!,
            nextDeductionDate = nextDeductionDate,
            merchant = merchant,
            umn = umn,
            accountLast4 = extractAccountLast4(message)
        )
    }

    /**
     * UPI-Mandate information for SBI Bank
     */
    data class UPIMandateInfo(
        override val amount: BigDecimal,
        override val nextDeductionDate: String?,
        override val merchant: String,
        override val umn: String?,
        override val accountLast4: String? = null
    ) : MandateInfo {
        override val dateFormat = "dd-MMM-yy"
    }

    private companion object {
        val FAILED_TXN = Regex("""\btxn\s+of\s+rs\.?\s*[0-9][^\n]*\bis\s+failed\b""")
        val MANDATE_DEBIT = Regex(
            """\bRs\.?\s*[0-9][0-9,]*(?:\.\d{1,2})?\s+has\s+been\s+debited\s+to\s+your\s+SBI\s+Credit\s+Card\s+[X*\d]+\s+against\s+recurring\s+e-mandate\b""",
            RegexOption.IGNORE_CASE
        )
        val MANDATE_DEBIT_MERCHANT = Regex("""\bMerchant:\s*(.+?)\s+SiHub\s+ID\b""", RegexOption.IGNORE_CASE)
        val NON_ASCII = Regex("[^\\p{ASCII}]")
        // Hyphen, non-breaking hyphen, figure dash, en/em dash and friends.
        val DASH_VARIANTS = Regex("[\\u2010\\u2011\\u2012\\u2013\\u2014\\u2015]")
        val VERIFIED_CARD_PURCHASE = Regex(
            """^\s*Rs\.?\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?\s+spent\s+on\s+your\s+SBI\s+Credit\s+Card\s+ending\s+(?:with\s+)?[0-9]{4}\b""",
            RegexOption.IGNORE_CASE
        )
        val REPORTED_LIMIT_LABEL = Regex("""(?:^|\.\s*)(?:Your\s+)?available\s+limit\s+is\b""", RegexOption.IGNORE_CASE)
        val REPORTED_RUPEE_LIMIT = Regex(
            """\s*Rs\.?\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)(?![\d,]|\.\d)(?:\s*$|\.\s*(?:$|If\s+not\s+done\s+by\s+you\b))""",
            RegexOption.IGNORE_CASE
        )
        val TXN_NUMBER_AMOUNT = Regex("""transaction\s+number\s+\d+\s+for\s+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        val PAYMENT_OF_AMOUNT = Regex("""payment\s+of\s+Rs\.?\s*([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        val SPENT_AMOUNT = Regex("""Rs\.?\s*([0-9,]+(?:\.\d{2})?)\s+spent""", RegexOption.IGNORE_CASE)
        val UPI_DEBITED_BY_AMOUNT = Regex("""debited\s+by\s+(\d+(?:,\d{3})*(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
        val UPI_CREDITED_BY_AMOUNT = Regex("""credited\s+by\s+Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
        val RS_DEBITED_AMOUNT = Regex("""Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)\s+(?:has\s+been\s+)?debited""", RegexOption.IGNORE_CASE)
        val INR_DEBITED_AMOUNT = Regex("""INR\s*(\d+(?:,\d{3})*(?:\.\d{2})?)\s+(?:has\s+been\s+)?debited""", RegexOption.IGNORE_CASE)
        val RS_CREDITED_AMOUNT = Regex("""Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)\s+(?:has\s+been\s+)?credited""", RegexOption.IGNORE_CASE)
        val INR_CREDITED_AMOUNT = Regex("""INR\s*(\d+(?:,\d{3})*(?:\.\d{2})?)\s+(?:has\s+been\s+)?credited""", RegexOption.IGNORE_CASE)
        val WITHDRAWN_AMOUNT = Regex("""withdrawn\s+Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        val TRANSFERRED_AMOUNT = Regex("""transferred\s+Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        val UPI_PAID_TO_AMOUNT = Regex("""paid\s+to\s+[\w.-]+@[\w]+\s+Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        val ATM_WITHDRAWAL_AMOUNT = Regex("""ATM\s+withdrawal\s+of\s+Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
        val YONO_CASH_AMOUNT = Regex("""Yono\s+Cash\s+Rs\.?\s*(\d+(?:,\d{3})*(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
    }
}
