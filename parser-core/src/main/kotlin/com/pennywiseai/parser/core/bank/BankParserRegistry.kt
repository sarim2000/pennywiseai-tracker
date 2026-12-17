package com.pennywiseai.parser.core.bank

class BankParserRegistry(private val parsers: List<BankParser>) {
    fun getParser(sender: String): BankParser? = parsers.firstOrNull { it.canHandle(sender) }

    /** As [BankParserFactory.parse]: parsers can share a sender, so the first one that parses the body wins. */
    fun parse(smsBody: String, sender: String, timestamp: Long): com.pennywiseai.parser.core.ParsedTransaction? =
        parsers.filter { it.canHandle(sender) }.firstNotNullOfOrNull { it.parse(smsBody, sender, timestamp) }
}
