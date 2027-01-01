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

    /** Banks whose emails were checked against real ones, so what the parser reads is saved without asking. */
    private val provenAliases = setOf("HDFC EMAIL")

    /** The other banks: their emails wait in Unrecognized for the user to add. */
    val askFirstAliases: Set<String> = aliases - provenAliases

    /** Banks that can arrive by email; only these can have an email/SMS duplicate. */
    val bankNames: Set<String> by lazy {
        aliases.mapNotNull { BankParserFactory.getParser(it)?.getBankName() }.toSet()
    }

    /** The domains read out of the box, by bank name, for the sender list in Settings. */
    val builtIn: Map<String, List<String>> by lazy {
        domains.entries.groupBy(
            { BankParserFactory.getParser(it.value)?.getBankName() ?: it.value },
            { it.key }
        )
    }

    /**
     * The sender key for a `From:` header such as `Bank Alerts <alerts@x.hdfcbank.net>`, or null.
     * A built-in bank gets its parser's alias; a sender the user added ([custom], each `name@domain`
     * or `@domain`) is its own key, so what the user teaches from it stays with it.
     */
    fun aliasFor(fromHeader: String, custom: Collection<String> = emptyList()): String? {
        val address = addressOf(fromHeader)
        val domain = domainOf(fromHeader)
        if (domain.isEmpty()) return null
        fun covers(d: String) = domain == d || domain.endsWith(".$d")
        domains.entries.firstOrNull { (d, _) -> covers(d) }?.let { return it.value }
        return custom.firstOrNull { if (it.startsWith('@')) covers(it.drop(1)) else it == address }
    }

    private fun addressOf(fromHeader: String) =
        fromHeader.substringAfterLast('<').substringBefore('>').trim().lowercase()

    /** The domain a `From:` header names, or "". */
    fun domainOf(fromHeader: String): String = addressOf(fromHeader).substringAfterLast('@', "")

    /** The bank behind a built-in email alias ("HDFC EMAIL" → "HDFC Bank"), or null. */
    fun bankFor(sender: String): String? =
        if (sender in aliases) BankParserFactory.getParser(sender)?.getBankName() else null

    /** Whether a transaction's sender is an email one, built-in or user-added. */
    fun isEmailSender(sender: String?): Boolean = sender != null && (sender in aliases || '@' in sender)

    /** `alerts@bank.in`, `@bank.in` or `bank.in` as the stored form, or null if it isn't one. */
    fun normalize(input: String): String? {
        val s = input.trim().lowercase()
        val withAt = if ('@' in s) s else "@$s"
        return withAt.takeIf { VALID.matches(it) }
    }

    /** Gmail search for the banks' (unless not [builtIn]) and [custom] senders' mail received after [afterEpochSeconds]. */
    fun query(afterEpochSeconds: Long, custom: Collection<String> = emptyList(), builtIn: Boolean = true): String =
        "from:(${((if (builtIn) domains.keys else emptyList()) + custom.map { it.removePrefix("@") }).joinToString(" OR ")}) after:$afterEpochSeconds"

    // Also keeps the Gmail query safe: no spaces, quotes or brackets get in.
    private val VALID = Regex("""[a-z0-9._%+-]*@[a-z0-9-]+(\.[a-z0-9-]+)*\.[a-z]{2,}""")
}
