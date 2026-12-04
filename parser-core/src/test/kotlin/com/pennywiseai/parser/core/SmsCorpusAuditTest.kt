package com.pennywiseai.parser.core

import com.pennywiseai.parser.core.bank.BankParserFactory
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Runs a phone's exported bank SMS through [BankParserFactory] and records what each one
 * parsed to. It is the JVM half of `scripts/sms-corpus-audit.sh`; it asserts nothing.
 *
 * Skipped unless `SMS_CORPUS_TSV` is set, so normal test runs never touch it.
 *
 * - `SMS_CORPUS_TSV`: input, one message per line, `sender<TAB>epochMillis<TAB>body`,
 *   where the body escapes `\` as `\\`, newlines as `\n` and carriage returns as `\r` (tabs already replaced).
 * - `SMS_CORPUS_OUT`: output TSV, one line per input line:
 *   `sender, status, parser, type, amount, currency, merchant, account, balance, date, body`.
 *   `status` is `OK`, `NONE` (no parser returned a transaction) or `ERR:<exception>`;
 *   for a miss `parser` is the first parser that claims the sender, or `-`.
 *
 * Both files hold real messages, so they must live outside the repository, and this test
 * prints nothing from them.
 */
class SmsCorpusAuditTest {

    private fun unescape(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                sb.append(
                    when (raw[i + 1]) {
                        'n' -> '\n'
                        'r' -> '\r'
                        else -> raw[i + 1]
                    }
                )
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun escape(value: Any?): String =
        value?.toString()
            ?.replace("\\", "\\\\")
            ?.replace("\r", "")
            ?.replace("\n", "\\n")
            ?.replace("\t", " ")
            ?: ""

    @Test
    fun auditCorpus() {
        val input = System.getenv("SMS_CORPUS_TSV")
        assumeTrue(input != null, "SMS_CORPUS_TSV not set; this audit only runs from scripts/sms-corpus-audit.sh")
        val output = System.getenv("SMS_CORPUS_OUT") ?: "$input.results.tsv"

        File(output).bufferedWriter().use { out ->
            File(input!!).forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val parts = line.split('\t', limit = 3)
                if (parts.size < 3) return@forEachLine
                val (sender, date, escapedBody) = parts
                val body = unescape(escapedBody)
                val timestamp = date.toLongOrNull() ?: 0L

                val result = runCatching { BankParserFactory.parse(body, sender, timestamp) }
                val parsed = result.getOrNull()
                val fields = when {
                    parsed != null -> listOf(
                        sender, "OK", parsed.bankName, parsed.type, parsed.amount.toPlainString(),
                        parsed.currency, parsed.merchant, parsed.accountLast4,
                        parsed.balance?.toPlainString(), date, escapedBody
                    )
                    else -> {
                        val status = result.exceptionOrNull()?.let { "ERR:${it::class.simpleName}" } ?: "NONE"
                        val claimedBy = BankParserFactory.getParser(sender)?.getBankName() ?: "-"
                        listOf(sender, status, claimedBy, "", "", "", "", "", "", date, escapedBody)
                    }
                }
                // The body is already escaped; escape only the parsed fields.
                out.write(fields.dropLast(1).joinToString("\t") { escape(it) })
                out.write("\t")
                out.write(escapedBody)
                out.newLine()
            }
        }
    }
}
