package com.pennywiseai.shared.data.statement

import com.pennywiseai.shared.data.model.SharedTransactionType

class PaytmSharedStatementParser : SharedStatementParser {
    private val date = Regex("""^(\d{1,2})\s+([A-Za-z]{3})(?:\s+(.+))?$""")
    private val time = Regex("""^(\d{1,2}):(\d{2})\s*([AaPp][Mm])(?:\s+(.+))?$""")
    private val period = Regex("""(\d{1,2})\s+([A-Za-z]{3})\s*['’](\d{2})\s*[-–]\s*(\d{1,2})\s+([A-Za-z]{3})\s*['’](\d{2})""")
    private val amount = Regex("""([+-])\s*(?:Rs\.?|₹)\s*([\d,]+(?:\.\d{1,2})?)\s*$""")
    private val reference = Regex("""UPI\s+Ref\s+No[:\s]+(\d+)""", RegexOption.IGNORE_CASE)
    private val account = Regex("""^(.+?)\s*[-–]\s*(\d{1,4})$""")
    private val anchors = listOf(
        "Cashback received from", "Money sent to", "Received from", "Paid to", "Paid for",
        "Recharge of", "Automatic payment for", "Automatic payment of", "Purchase of"
    )
    private val blockedAnchors = listOf("Money blocked for", "Money unblocked for")
    private val detail = listOf("UPI ID", "UPI Ref", "Note:", "Tag:", "#", "Order ID", "Rs.")

    override fun canHandle(text: String): Boolean =
        text.contains("paytm", true) && text.contains("upi ref no", true)

    override fun parse(text: String): List<SharedParsedStatementTransaction> {
        val range = period.find(text)?.groupValues ?: return emptyList()
        val startYear = 2000 + range[3].toInt()
        val endYear = 2000 + range[6].toInt()
        val endDay = range[4].toInt()
        val endMonth = STATEMENT_MONTHS[range[5].lowercase()] ?: return emptyList()
        val end = checkedIstDate(endYear, endMonth, endDay, 23, 59) ?: return emptyList()
        return split(text).mapNotNull { block -> parseBlock(block, startYear, endYear, end) }
    }

    override fun recognizedRows(text: String, parsedCount: Int): Int =
        split(text).count { block -> block.lines.firstOrNull()?.let { !isBlocked(it) } == true }

    private data class Block(val day: List<String>, val time: List<String>, val lines: MutableList<String>)

    private fun split(text: String): List<Block> {
        val rows = mutableListOf<Block>()
        var pending: List<String>? = null
        var current: Block? = null

        for (raw in text.lineSequence()) {
            var line = raw.replace('\u202F', ' ').replace('\u00A0', ' ').trim()
            if (line.isEmpty() || isHeader(line)) continue
            val day = date.matchEntire(line)?.groupValues
            if (day != null && day[2].lowercase() in STATEMENT_MONTHS) {
                pending = day
                line = day[3]
                if (line.isEmpty()) continue
            }
            val clock = time.matchEntire(line)?.groupValues
            if (clock != null && pending != null) {
                current = Block(pending, clock, mutableListOf())
                rows.add(current)
                if (clock[4].isNotBlank()) current.lines.add(clock[4])
            } else {
                current?.lines?.add(line)
            }
            pending = null
        }
        return rows
    }

    private fun parseBlock(block: Block, startYear: Int, endYear: Int, end: Long): SharedParsedStatementTransaction? {
        val first = block.lines.firstOrNull() ?: return null
        if (isBlocked(first)) return null
        val direction = block.lines.firstNotNullOfOrNull(amount::matchEntire)
            ?: block.lines.firstNotNullOfOrNull(amount::find)
            ?: return null
        val value = amountToMinor(direction.groupValues[2])?.takeIf { it > 0 } ?: return null
        val day = block.day[1].toInt()
        val month = STATEMENT_MONTHS[block.day[2].lowercase()] ?: return null
        val hour = twelveHour(block.time[1].toInt(), block.time[3]) ?: return null
        val minute = block.time[2].toInt()
        val lastYear = checkedIstDate(endYear, month, day, hour, minute)
        val timestamp = lastYear?.takeIf { it <= end }
            ?: checkedIstDate(startYear, month, day, hour, minute)?.takeIf { it <= end }
            ?: return null

        val accountMatch = readAccount(block.lines)
        val merchant = readMerchant(first, block.lines)
        return SharedParsedStatementTransaction(
            amountMinor = value,
            transactionType = if (direction.groupValues[1] == "+") SharedTransactionType.INCOME else SharedTransactionType.EXPENSE,
            merchant = merchant,
            reference = block.lines.firstNotNullOfOrNull { reference.find(it)?.groupValues?.get(1) },
            accountLast4 = accountMatch?.groupValues?.get(2),
            bankName = accountMatch?.groupValues?.get(1)?.trim() ?: "Paytm",
            timestampEpochMillis = timestamp,
            rawText = block.lines.joinToString("\n"),
            usesLegacyPdfHash = false,
            ruleLocalTimestamp = statementRuleTime(timestamp, hasClock = true)
        )
    }

    private fun readMerchant(first: String, lines: List<String>): String {
        val prefix = anchors.firstOrNull { first.startsWith(it, true) }
        val name = first.drop(prefix?.length ?: 0).trim()
        val inline = INLINE_FIELD.find(name)
        if (inline != null) return name.take(inline.range.first).trim()
        val continuation = lines.drop(1).take(2).takeWhile { line ->
            detail.none { line.startsWith(it, true) } && !amount.matches(line) && !account.matches(line)
        }
        return (listOf(name) + continuation).joinToString(" ")
    }

    private fun readAccount(lines: List<String>): MatchResult? {
        val amountIndex = lines.indexOfFirst(amount::matches)
        if (amountIndex > 1) {
            val before = lines.subList(maxOf(1, amountIndex - 2), amountIndex)
                .filterNot { line -> detail.any { line.startsWith(it, true) } }
            account.matchEntire(before.joinToString(" "))?.let { return it }
        }
        return lines.drop(1).asReversed().firstNotNullOfOrNull { line ->
            account.matchEntire(line.replace(CATEGORY_MARKER, ""))
        }
    }

    private fun isBlocked(line: String): Boolean = blockedAnchors.any { line.startsWith(it, true) }

    private fun isHeader(line: String): Boolean = HEADERS.any { line.startsWith(it, true) } || line == "Time"

    private companion object {
        val INLINE_FIELD = Regex("""\s+(?:Note:|Tag:|UPI ID:|UPI Ref No:)|\s+[+-]\s*(?:Rs\.?|₹)""", RegexOption.IGNORE_CASE)
        val CATEGORY_MARKER = Regex("""^#\s*\S+\s+""")
        val HEADERS = listOf("Page ", "For any queries", "Contact Us", "Passbook Payments History", "All payments done by you", "Date &", "Transaction Details")
    }
}
