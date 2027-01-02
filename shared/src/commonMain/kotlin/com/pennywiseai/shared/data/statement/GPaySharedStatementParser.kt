package com.pennywiseai.shared.data.statement

import com.pennywiseai.shared.data.model.SharedTransactionType

class GPaySharedStatementParser : SharedStatementParser {
    private val anchor = Regex("""^(Paid\s+to|Received\s+from|Self\s+transfer\s+to)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val reference = Regex("""UPI\s+(?:Transaction\s+ID|reference\s+number)\s*[:\-]?\s*(\d+)""", RegexOption.IGNORE_CASE)

    // The newer layout masks the number ("UPI reference number: ********3406"): it marks the
    // row's ID line but gives no reference (#2003).
    private val referenceLine = Regex(
        """UPI\s+(?:Transaction\s+ID\s*[:\-]?\s*\d|reference\s+number\s*[:\-]?\s*[*xX\d])""",
        RegexOption.IGNORE_CASE
    )
    private val account = Regex("""^Paid\s+(?:by|to)\s+(.*?)\s*[Xx*]*(\d{4})$""", RegexOption.IGNORE_CASE)
    private val date = Regex("""^(\d{1,2})\s+([A-Za-z]{3}),?(?:\s+(20\d{2}))?(?:\s+(.+))?$""")
    private val year = Regex("""^(20\d{2})$""")
    private val clock = Regex("""^(\d{1,2}):(\d{2})\s*([AaPp][Mm])(?:\s+(.+))?$""")
    private val amount = Regex("""(?:₹|Rs\.?)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)\s*$""")

    override fun canHandle(text: String): Boolean {
        val lower = text.lowercase()
        return ("gpay" in lower || "google pay" in lower) &&
            ("upi transaction id" in lower || "upi reference number" in lower)
    }

    override fun parse(text: String): List<SharedParsedStatementTransaction> = split(text).mapNotNull(::parseRow)

    override fun recognizedRows(text: String, parsedCount: Int): Int = split(text).size

    private data class Block(
        val date: List<String>?,
        var year: String?,
        var clock: List<String>?,
        val lines: MutableList<String> = mutableListOf()
    )

    private fun split(text: String): List<Block> {
        val rows = mutableListOf<Block>()
        var current: Block? = null
        var pendingDate: List<String>? = null
        var pendingYear: String? = null
        var pendingClock: List<String>? = null
        var awaitingAccount = false

        fun start(line: String) {
            val amountPart = amount.find(line)
            val merchantPart = if (amountPart == null) line else line.take(amountPart.range.first).trimEnd()
            val block = Block(pendingDate, pendingYear, pendingClock, mutableListOf(merchantPart))
            amountPart?.let { block.lines.add(it.value) }
            current = block
            rows.add(block)
            pendingDate = null
            pendingYear = null
            pendingClock = null
            awaitingAccount = false
        }

        for (raw in text.lineSequence()) {
            var line = raw.replace(SPACE, " ").trim()
            if (line.isEmpty()) continue
            val day = date.matchEntire(line)?.groupValues
            if (day != null && day[2].lowercase() in STATEMENT_MONTHS) {
                pendingDate = day
                pendingYear = day[3].ifBlank { null }
                line = day[4]
                if (line.isEmpty()) continue
            } else if (pendingDate != null && year.matches(line)) {
                pendingYear = line
                continue
            }

            clock.matchEntire(line)?.groupValues?.let { time ->
                when {
                    pendingDate != null -> pendingClock = time
                    current?.clock == null -> current?.clock = time
                }
                line = time[4]
            }
            if (line.isEmpty()) continue
            if (pendingDate == null && awaitingAccount && account.matches(line)) {
                current?.lines?.add(line)
                awaitingAccount = false
            } else if (anchor.matches(line)) {
                start(line)
            } else if (pendingDate == null) {
                current?.let {
                    it.lines.add(line)
                    if (referenceLine.containsMatchIn(line)) awaitingAccount = true
                }
            }
        }
        return rows
    }

    private fun parseRow(row: Block): SharedParsedStatementTransaction? {
        val date = row.date ?: return null
        val year = row.year?.toIntOrNull() ?: return null
        val day = date[1].toIntOrNull() ?: return null
        val month = STATEMENT_MONTHS[date[2].lowercase()] ?: return null
        val hour = row.clock?.let { twelveHour(it[1].toInt(), it[3]) ?: return null } ?: 12
        val minute = row.clock?.get(2)?.toInt() ?: 0
        val timestamp = checkedIstDate(year, month, day, hour, minute) ?: return null
        val merchant = anchor.matchEntire(row.lines.first()) ?: return null
        val amount = row.lines.firstNotNullOfOrNull { line ->
            amount.matchEntire(line)?.groupValues?.get(1)?.let(::amountToMinor)
        } ?: return null
        if (amount !in 1..1_000_000_000L) return null
        val accountMatch = row.lines.drop(1).firstNotNullOfOrNull(account::matchEntire)
        val type = when {
            merchant.groupValues[1].startsWith("Paid", true) -> SharedTransactionType.EXPENSE
            merchant.groupValues[1].startsWith("Self", true) -> SharedTransactionType.TRANSFER
            else -> SharedTransactionType.INCOME
        }
        return SharedParsedStatementTransaction(
            amountMinor = amount,
            transactionType = type,
            merchant = if (type == SharedTransactionType.TRANSFER) merchant.value else merchant.groupValues[2].trim(),
            reference = row.lines.firstNotNullOfOrNull { reference.find(it)?.groupValues?.get(1) },
            accountLast4 = accountMatch?.groupValues?.get(2),
            bankName = accountMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: "UPI (GPay)",
            timestampEpochMillis = timestamp,
            rawText = row.lines.joinToString("\n"),
            // The old reader timestamped every GPay transaction at the time of import.
            usesLegacyPdfHash = false,
            ruleLocalTimestamp = statementRuleTime(timestamp, hasClock = row.clock != null)
        )
    }

    private companion object {
        val SPACE = Regex("""[\u00A0\u202F\u2007\t]""")
    }
}
