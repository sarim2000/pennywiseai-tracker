package com.pennywiseai.shared.data.statement

import com.pennywiseai.shared.data.model.SharedTransactionType

/** Reads ICICI's date, amount and balance columns even when the PDF loses their positions. */
class IciciSharedStatementParser : SharedStatementParser {
    override fun canHandle(text: String): Boolean {
        val lower = text.lowercase()
        return "icici" in lower && "particulars" in lower && "withdrawals" in lower && "deposits" in lower
    }

    override fun parse(text: String): List<SharedParsedStatementTransaction> {
        val lines = text.lineSequence().flatMap(::splitInlineRow).map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val rows = findRows(lines)
        val last4 = ACCOUNT.find(text)?.groupValues?.get(1)?.takeLast(4)
        var previousBalance = openingBalance(lines)
        return rows.mapIndexedNotNull { index, row ->
            val description = descriptionFor(rows, index, lines)
            val before = previousBalance
            previousBalance = row.balance
            val type = when {
                before != null && row.balance == before - row.amount -> SharedTransactionType.EXPENSE
                before != null && row.balance == before + row.amount -> SharedTransactionType.INCOME
                before == null -> guessFirstDirection(description)
                else -> return@mapIndexedNotNull null
            }
            val narration = description.joinToString(" ").take(500).ifBlank { null }
            SharedParsedStatementTransaction(
                amountMinor = row.amount,
                transactionType = type,
                merchant = merchantFrom(description),
                reference = narration?.let { REFERENCE.findAll(it).lastOrNull()?.value },
                accountLast4 = last4,
                bankName = "ICICI Bank",
                timestampEpochMillis = row.timestamp,
                rawText = narration.orEmpty(),
                note = narration,
                balanceAfterMinor = row.balance,
                usesLegacyPdfHash = false,
                ruleLocalTimestamp = statementRuleTime(row.timestamp, hasClock = false)
            )
        }
    }

    override fun recognizedRows(text: String, parsedCount: Int): Int =
        text.lineSequence().flatMap(::splitInlineRow).count { date(it.trim()) != null }

    private data class Row(val timestamp: Long, val amount: Long, val balance: Long, val dateLine: Int, val balanceLine: Int)

    private fun splitInlineRow(raw: String): Sequence<String> {
        val match = INLINE_ROW.matchEntire(raw.trim()) ?: return sequenceOf(raw)
        return sequenceOf(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
    }

    private fun findRows(lines: List<String>): List<Row> {
        val rows = mutableListOf<Row>()
        var index = 0
        while (index < lines.size) {
            val stamp = date(lines[index])
            if (stamp == null) {
                index++
                continue
            }
            // Stop at the next date so a malformed entry can't take that row's values.
            val amounts = (index + 1 until minOf(index + 7, lines.size)).asSequence()
                .takeWhile { date(lines[it]) == null }
                .mapNotNull { line -> MONEY.matchEntire(lines[line])?.value?.let(::amountToMinor)?.let { line to it } }
                .take(2)
                .toList()
            if (amounts.size == 2 && amounts[0].second > 0) {
                rows += Row(stamp, amounts[0].second, amounts[1].second, index, amounts[1].first)
                index = amounts[1].first + 1
            } else {
                index++
            }
        }
        return rows
    }

    private fun descriptionFor(rows: List<Row>, index: Int, lines: List<String>): List<String> {
        val row = rows[index]
        val before = rows.getOrNull(index - 1)
        val next = rows.getOrNull(index + 1)
        val header = (0 until row.dateLine).lastOrNull { lines[it].equals("BALANCE", true) } ?: -1
        val start = leadingStart(lines, (before?.balanceLine ?: header) + 1, row.dateLine)
        val end = if (next == null) lines.size else leadingStart(lines, row.balanceLine + 1, next.dateLine)
        return (lines.subList(start, row.dateLine) +
            lines.subList(row.dateLine + 1, row.balanceLine).filterNot(MONEY::matches) +
            lines.subList(row.balanceLine + 1, end).takeWhile { !NOISE.containsMatchIn(it) })
            .filterNot(NOISE::containsMatchIn)
    }

    private fun leadingStart(lines: List<String>, start: Int, date: Int): Int =
        (start until date).firstOrNull { index -> STARTS.any { lines[index].startsWith(it, true) } } ?: date

    private fun openingBalance(lines: List<String>): Long? {
        val index = lines.indexOfFirst(OPENING::containsMatchIn)
        if (index < 0) return null
        return lines.drop(index).take(6).takeWhile { date(it) == null }.firstNotNullOfOrNull { line ->
            MONEY.findAll(line).lastOrNull()?.value?.let(::amountToMinor)
        }
    }

    private fun merchantFrom(description: List<String>): String? {
        val channelName = description.firstNotNullOfOrNull { PAYEE.find(it)?.groupValues?.get(1)?.trim() }
        if (!channelName.isNullOrBlank()) return channelName
        if (description.any { it.startsWith("Int on", true) || it.startsWith("Int.Pd", true) }) return "Interest"
        return description.firstOrNull()?.take(80)
    }

    private fun guessFirstDirection(description: List<String>): SharedTransactionType {
        val text = description.joinToString(" ").lowercase()
        return if (INCOME_HINTS.any { it in text }) SharedTransactionType.INCOME else SharedTransactionType.EXPENSE
    }

    private fun date(text: String): Long? {
        val (day, month, year) = DATE.matchEntire(text)?.destructured ?: return null
        return checkedIstDate(year.toInt(), month.toInt(), day.toInt())
    }

    private companion object {
        val DATE = Regex("""(\d{2})-(\d{2})-(\d{4})""")
        val MONEY = Regex("""-?[0-9][0-9,]*\.\d{2}""")
        val INLINE_ROW = Regex("""(\d{2}-\d{2}-\d{4})\s+(.+?)\s+(\d[\d,]*\.\d{2})\s+(-?\d[\d,]*\.\d{2})""")
        val REFERENCE = Regex("""(?<!\d)\d{12}(?!\d)""")
        val ACCOUNT = Regex("""(?:Account\s+(?:No\.?|Number)|A/C\s+(?:No\.?|Number))\s*[:#]?\s*(\d{6,20})""", RegexOption.IGNORE_CASE)
        val PAYEE = Regex("""^(?:UPI|VIN|VSI|BIL|IMPS|NEFT|RTGS)/([^/]+)""", RegexOption.IGNORE_CASE)
        val OPENING = Regex("""\bB/F\b|opening balance""", RegexOption.IGNORE_CASE)
        val NOISE = Regex("""^page \d+|^(DATE|MODE\**|PARTICULARS|DEPOSITS|WITHDRAWALS|BALANCE)$""", RegexOption.IGNORE_CASE)
        val STARTS = listOf("UPI/", "VIN/", "VSI/", "BIL/", "IMPS/", "NEFT", "RTGS", "MMT/", "ACH/", "NFS/", "ATM/", "CMS/", "INF/", "Int on", "Int.Pd", "CLG/", "BY CASH", "TO CASH")
        val INCOME_HINTS = listOf("int on", "int.pd", "salary", "refund", "reversal", "cashback", "by cash")
    }
}
