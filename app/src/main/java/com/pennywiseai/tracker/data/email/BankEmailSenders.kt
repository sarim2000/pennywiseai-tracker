package com.pennywiseai.tracker.data.email

import com.pennywiseai.parser.core.bank.BankParserFactory

/**
 * The only mail PennyWise reads: alert emails from these bank domains. Each maps
 * to a sender alias its SMS parser accepts. The aliases are never SMS headers, so
 * the duplicate check can tell an email-booked row from an SMS-booked one.
 */
object BankEmailSenders {

    // ponytail: domains from the banks' alert addresses (old and RBI-mandated .bank.in),
    // not yet checked against real mail; correct them as samples come in.
    private val domains: Map<String, String> = linkedMapOf(
        "hdfcbank.net" to "HDFC EMAIL",
        "hdfcbank.bank.in" to "HDFC EMAIL",
        "icicibank.com" to "ICICI EMAIL",
        "icici.bank.in" to "ICICI EMAIL",
        "sbi.co.in" to "SBI EMAIL",
        "sbi.bank.in" to "SBI EMAIL",
        "axisbank.com" to "AXISBANK EMAIL",
        "axis.bank.in" to "AXISBANK EMAIL",
        "kotak.com" to "KOTAK EMAIL",
        "kotak.bank.in" to "KOTAK EMAIL",
    )

    val aliases: Set<String> = domains.values.toSet()

    /** Banks that can arrive by email; only these can have an email/SMS duplicate. */
    val bankNames: Set<String> by lazy {
        aliases.mapNotNull { BankParserFactory.getParser(it)?.getBankName() }.toSet()
    }

    /** The alias for a `From:` header such as `Bank Alerts <alerts@x.hdfcbank.net>`, or null. */
    fun aliasFor(fromHeader: String): String? {
        val domain = fromHeader.substringAfterLast('@').substringBefore('>').trim().lowercase()
        if (domain.isEmpty()) return null
        return domains.entries.firstOrNull { (d, _) -> domain == d || domain.endsWith(".$d") }?.value
    }

    /** Gmail search for these banks' mail received after [afterEpochSeconds]. */
    fun query(afterEpochSeconds: Long): String =
        "from:(${domains.keys.joinToString(" OR ")}) after:$afterEpochSeconds"
}
