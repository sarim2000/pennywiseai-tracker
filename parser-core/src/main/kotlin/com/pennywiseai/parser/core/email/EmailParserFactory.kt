package com.pennywiseai.parser.core.email

/**
 * Entry point for resolving an [EmailParser] and parsing email or raw `.eml` inputs.
 */
object EmailParserFactory {

    fun getSupportedSenderFilters(): List<String> =
        EmailParserRegistry.getSupportedSenderFilters()

    /**
     * Returns true if [sender] matches any registered [EmailParser]'s sender filters
     * (after RFC 2047 decoding).
     */
    fun isSupportedSender(sender: String): Boolean {
        val decoded = EmailTextExtractor.decodeRfc2047(sender).trim().lowercase()
        if (decoded.isEmpty()) return false
        return getSupportedSenderFilters().any { decoded.contains(it) }
    }

    /**
     * Returns the first parser claiming support for [sender] and [subject], decoding RFC 2047
     * encoded-words in both before matching.
     */
    fun getParser(sender: String, subject: String): EmailParser? {
        val decodedSender = EmailTextExtractor.decodeRfc2047(sender).trim()
        val decodedSubject = EmailTextExtractor.decodeRfc2047(subject).trim()
        return EmailParserRegistry.getAllParsers().firstOrNull { parser ->
            parser.canHandle(decodedSender, decodedSubject)
        }
    }

    /**
     * Parses structured email fields (plain text, HTML, quoted-printable, or full RFC 2822 `.eml`).
     */
    fun parseEmail(
        subject: String,
        body: String,
        sender: String,
        timestamp: Long = 0L
    ): com.pennywiseai.parser.core.ParsedTransaction? =
        parseEmailDetailed(subject, body, sender, timestamp).transaction

    /**
     * Parses email fields and returns metadata alongside any matched transaction.
     */
    fun parseEmailDetailed(
        subject: String,
        body: String,
        sender: String,
        timestamp: Long = 0L
    ): EmailParseResult {
        val extracted = EmailTextExtractor.extract(
            rawInput = body,
            fallbackSender = sender,
            fallbackSubject = subject,
            fallbackTimestamp = timestamp
        )
        val effectiveTimestamp = extracted.receivedAtMillis
        val normalizedBody = extracted.plainText
        val candidates = buildList {
            getParser(extracted.sender, extracted.subject)?.let { add(it) }
            // Fallback: if sender wasn't provided (e.g. manual paste), try parsers whose subject check passed
            if (extracted.sender.isBlank()) {
                EmailParserRegistry.getAllParsers().forEach { parser ->
                    if (parser !in this && parser.canHandle("", extracted.subject)) {
                        add(parser)
                    }
                }
            }
        }

        for (parser in candidates) {
            val result = parser.parseDetailed(
                subject = extracted.subject,
                body = normalizedBody,
                sender = extracted.sender,
                timestamp = effectiveTimestamp
            )
            if (result.transaction != null) {
                return result
            }
        }

        return EmailParseResult(
            transaction = null,
            parserBankName = candidates.firstOrNull()?.getBankName(),
            normalizedText = normalizedBody,
            usedBodyDateOnly = false
        )
    }
}
