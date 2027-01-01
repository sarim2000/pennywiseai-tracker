package com.pennywiseai.tracker.data.email

/**
 * Whether Gmail confirmed that an email really came from the domain in its `From:` header (DMARC).
 * Anyone can write a bank's address there, so a payment is only saved on its own when this is [PASS].
 */
enum class SenderProof {
    PASS,

    /** Gmail says it isn't from that domain. */
    FAIL,

    /** Gmail didn't say: the domain has no DMARC record, or the header is missing or unreadable. */
    UNKNOWN;

    companion object {
        /**
         * [topAuthResults] is the mail's first `Authentication-Results` header. Gmail puts its own above
         * whatever came with the mail, so any other is the sender's word and is never to be passed here.
         */
        fun of(topAuthResults: String?, fromHeader: String): SenderProof {
            val header = topAuthResults ?: return UNKNOWN
            if (header.substringBefore(';').trim().substringBefore(' ').lowercase() != GMAIL) return UNKNOWN
            // The sender picks some of this text (its bounce address), so a result it wrote itself could be
            // in here next to Gmail's. Two of them can't be told apart for sure: trust neither.
            if (DMARC.findAll(header).count() != 1) return UNKNOWN
            val result = withoutComments(header).split(';').map { it.trim() }.firstOrNull { it.startsWith("dmarc=", ignoreCase = true) }
                ?: return UNKNOWN
            return when (RESULT.find(result)?.groupValues?.get(1)?.lowercase()) {
                "pass" -> {
                    val proven = HEADER_FROM.find(result)?.groupValues?.get(1)?.lowercase() ?: return UNKNOWN
                    val from = BankEmailSenders.domainOf(fromHeader)
                    if (from == proven || from.endsWith(".$proven")) PASS else FAIL
                }
                "fail" -> FAIL
                else -> UNKNOWN
            }
        }

        /** Drops `(…)`, nested ones too, and quoted text: neither holds a result, and both can hold a `;`. */
        private fun withoutComments(s: String): String = buildString {
            var depth = 0
            var quoted = false
            for (c in s) {
                when {
                    c == '"' && depth == 0 -> quoted = !quoted
                    quoted -> Unit
                    c == '(' -> depth++
                    c == ')' && depth > 0 -> depth--
                    depth == 0 -> append(c)
                }
            }
        }

        private const val GMAIL = "mx.google.com"
        private val DMARC = Regex("""dmarc\s*=""", RegexOption.IGNORE_CASE)
        private val RESULT = Regex("""^dmarc=(\w+)""", RegexOption.IGNORE_CASE)
        private val HEADER_FROM = Regex("""\sheader\.from=([a-z0-9-]+(?:\.[a-z0-9-]+)+)(?=\s|$)""", RegexOption.IGNORE_CASE)
    }
}
