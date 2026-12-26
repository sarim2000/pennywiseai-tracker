package com.pennywiseai.parser.core.bank

/**
 * Parser for The West Bengal State Co-operative Bank Ltd (WBSCBL, India).
 *
 * Handles formats like:
 * - "Your a/c no. XXXXXXXXXXXX is debited for Rs.96.00 on 09-12-26 and credited to
 *    a/c no. XXXXXXXXXXXX (UPI Ref no 634312247893743).WBSCBL"
 *
 * Common senders: JX-WBSCBL-S, JD-WBSCBL-S, VM-WBSCBL-S, JK-WBCBL-S (the bank also
 * sends under the shorter WBCBL token).
 * Currency: INR (Indian Rupee)
 */
class WBSCBLBankParser : BaseIndianBankParser() {

    override fun getBankName() = "West Bengal State Co-operative Bank"

    override fun canHandle(sender: String): Boolean {
        val s = sender.uppercase()
        return s.contains("WBSCBL") || s.contains("WBCBL")
    }

    // The UPI debit SMS names only a fully masked destination account, so the base
    // finds no payee; label it like other Indian parsers do.
    override fun extractMerchant(message: String, sender: String): String? =
        super.extractMerchant(message, sender)
            ?: if (message.contains("UPI", ignoreCase = true) && message.contains("debited", ignoreCase = true)) "UPI Payment" else null
}
