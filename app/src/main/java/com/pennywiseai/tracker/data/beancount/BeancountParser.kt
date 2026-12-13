package com.pennywiseai.tracker.data.beancount

import java.io.BufferedReader
import java.io.Reader
import java.io.StringReader
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.regex.Pattern
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Universal, pure-Kotlin Beancount ledger parser.
 * Zero Android dependencies — fully testable on plain JVM.
 */
@Singleton
class BeancountParser @Inject constructor() {

    companion object {
        private val DATE_REGEX = Pattern.compile("""^(\d{4}[-/]\d{2}[-/]\d{2})(.*)""")
        private val METADATA_REGEX = Pattern.compile("""^\s*([a-z][a-zA-Z0-9_-]*):\s*(.*)""")
        private val POSTING_REGEX = Pattern.compile("""^\s*([A-Z][a-zA-Z0-9_-]*(?::[a-zA-Z0-9_-]+)*)(.*)""")
        private val AMOUNT_CURRENCY_REGEX = Pattern.compile("""^\s*([-+]?[\d,]+(?:\.\d+)?)\s+([A-Za-z0-9_'.-]+)(.*)""")
        private val TAG_OR_LINK_REGEX = Pattern.compile("""([#^][a-zA-Z0-9_\-\./]+)""")
    }

    /**
     * Parses the full content from a [Reader] into a structured [BeancountLedger].
     */
    fun parse(reader: Reader): BeancountLedger {
        val bufferedReader = if (reader is BufferedReader) reader else BufferedReader(reader)
        val directives = mutableListOf<BeancountDirective>()
        var ignoredLines = 0

        var currentTransaction: MutableTransaction? = null
        var currentDirectiveMetadataTarget: MutableMap<String, String>? = null

        fun finalizeCurrentTransaction() {
            currentTransaction?.let { tx ->
                directives.add(tx.toImmutable())
            }
            currentTransaction = null
            currentDirectiveMetadataTarget = null
        }

        bufferedReader.forEachLine { rawLine ->
            val trimmed = rawLine.trim()

            // Skip comments and blank lines
            if (trimmed.isEmpty() || trimmed.startsWith(";") || trimmed.startsWith("* ")) {
                if (trimmed.startsWith(";")) ignoredLines++
                return@forEachLine
            }

            // Check if this line is an indented child line (metadata or posting)
            val isIndented = rawLine.startsWith(" ") || rawLine.startsWith("\t")

            if (isIndented) {
                if (currentTransaction != null) {
                    val metaMatch = METADATA_REGEX.matcher(rawLine)
                    if (metaMatch.matches()) {
                        val key = metaMatch.group(1)?.trim() ?: ""
                        val rawVal = metaMatch.group(2)?.trim() ?: ""
                        val cleanVal = stripQuotes(rawVal)
                        if (key.isNotEmpty()) {
                            currentDirectiveMetadataTarget?.put(key, cleanVal)
                        }
                    } else {
                        // Attempt to parse as posting
                        val posting = parsePosting(rawLine)
                        if (posting != null) {
                            currentTransaction!!.postings.add(posting)
                            // Sub-metadata on postings will target the posting's metadata map
                            currentDirectiveMetadataTarget = posting.metadata
                        } else {
                            ignoredLines++
                        }
                    }
                } else if (currentDirectiveMetadataTarget != null) {
                    val metaMatch = METADATA_REGEX.matcher(rawLine)
                    if (metaMatch.matches()) {
                        val key = metaMatch.group(1)?.trim() ?: ""
                        val rawVal = metaMatch.group(2)?.trim() ?: ""
                        val cleanVal = stripQuotes(rawVal)
                        if (key.isNotEmpty()) {
                            currentDirectiveMetadataTarget!!.put(key, cleanVal)
                        }
                    } else {
                        ignoredLines++
                    }
                } else {
                    ignoredLines++
                }
                return@forEachLine
            }

            // Non-indented line: closes any in-progress transaction
            finalizeCurrentTransaction()

            val dateMatch = DATE_REGEX.matcher(trimmed)
            if (!dateMatch.matches()) {
                // Not a dated directive (e.g. option, plugin, include)
                ignoredLines++
                return@forEachLine
            }

            val rawDateStr = dateMatch.group(1) ?: run {
                ignoredLines++
                return@forEachLine
            }
            val dateStr = rawDateStr.replace('/', '-')
            val date = try {
                LocalDate.parse(dateStr, DateTimeFormatter.ISO_LOCAL_DATE)
            } catch (e: Exception) {
                ignoredLines++
                return@forEachLine
            }

            val rest = (dateMatch.group(2) ?: "").trim()
            val tokens = splitFirstToken(rest)
            val directiveType = tokens.first

            when (directiveType) {
                "balance" -> {
                    val bal = parseBalance(date, tokens.second)
                    if (bal != null) {
                        directives.add(bal)
                        val metaMap = mutableMapOf<String, String>()
                        currentDirectiveMetadataTarget = metaMap
                    } else {
                        ignoredLines++
                    }
                }
                "open" -> {
                    val op = parseOpen(date, tokens.second)
                    if (op != null) {
                        directives.add(op)
                        val metaMap = mutableMapOf<String, String>()
                        currentDirectiveMetadataTarget = metaMap
                    } else {
                        ignoredLines++
                    }
                }
                "commodity" -> {
                    val currency = tokens.second.trim()
                    val comm = BeancountCommodity(date, currency)
                    directives.add(comm)
                }
                "event", "custom" -> {
                    val parts = extractQuotedStrings(tokens.second)
                    val (tags, links) = extractTagsAndLinks(tokens.second)
                    val metaMap = mutableMapOf<String, String>()
                    val custom = BeancountCustom(
                        date = date,
                        type = directiveType,
                        values = parts,
                        tags = tags,
                        links = links,
                        metadata = metaMap
                    )
                    directives.add(custom)
                    currentDirectiveMetadataTarget = metaMap
                }
                "*", "!", "txn" -> {
                    // Transaction directive!
                    val tx = parseTransactionHeader(date, directiveType, tokens.second)
                    currentTransaction = tx
                    currentDirectiveMetadataTarget = tx.metadata
                }
                else -> {
                    // Check if it's a flag-less transaction or custom
                    if (tokens.second.contains("\"")) {
                        val tx = parseTransactionHeader(date, "*", rest)
                        currentTransaction = tx
                        currentDirectiveMetadataTarget = tx.metadata
                    } else {
                        ignoredLines++
                    }
                }
            }
        }

        finalizeCurrentTransaction()
        return BeancountLedger(directives, ignoredLines)
    }

    fun parse(text: String): BeancountLedger = parse(StringReader(text))

    private fun parseTransactionHeader(
        date: LocalDate,
        flag: String,
        restOfLine: String
    ): MutableTransaction {
        val quotedStrings = extractQuotedStrings(restOfLine)
        val payee: String
        val narration: String

        if (quotedStrings.size >= 2) {
            payee = quotedStrings[0]
            narration = quotedStrings[1]
        } else if (quotedStrings.size == 1) {
            payee = ""
            narration = quotedStrings[0]
        } else {
            payee = ""
            narration = ""
        }

        val (tags, links) = extractTagsAndLinks(restOfLine)

        return MutableTransaction(
            date = date,
            flag = flag,
            payee = payee,
            narration = narration,
            tags = tags.toMutableSet(),
            links = links.toMutableSet(),
            metadata = mutableMapOf(),
            postings = mutableListOf()
        )
    }

    private fun extractTagsAndLinks(input: String): Pair<Set<String>, Set<String>> {
        val tags = mutableSetOf<String>()
        val links = mutableSetOf<String>()
        val matcher = TAG_OR_LINK_REGEX.matcher(input)
        while (matcher.find()) {
            val token = matcher.group(1) ?: continue
            if (token.startsWith("#")) {
                tags.add(token.substring(1))
            } else if (token.startsWith("^")) {
                links.add(token.substring(1))
            }
        }
        return Pair(tags, links)
    }

    private fun parsePosting(rawLine: String): MutablePosting? {
        val trimmed = rawLine.trim()
        val postingMatch = POSTING_REGEX.matcher(trimmed)
        if (!postingMatch.matches()) return null

        val account = postingMatch.group(1) ?: return null
        val remainder = (postingMatch.group(2) ?: "").trim()

        if (remainder.isEmpty()) {
            // Posting without amount (inferred balancing posting)
            return MutablePosting(account = account, amount = null, currency = null)
        }

        val amtMatch = AMOUNT_CURRENCY_REGEX.matcher(remainder)
        if (amtMatch.find()) {
            val amtStr = amtMatch.group(1)?.replace(",", "") ?: return null
            val currency = amtMatch.group(2) ?: return null
            val amount = try {
                BigDecimal(amtStr)
            } catch (e: Exception) {
                null
            }
            return MutablePosting(
                account = account,
                amount = amount,
                currency = currency
            )
        }

        return MutablePosting(account = account, amount = null, currency = null)
    }

    private fun parseBalance(date: LocalDate, line: String): BeancountBalance? {
        val tokens = line.trim().split(Regex("""\s+"""))
        if (tokens.size < 3) return null
        val account = tokens[0]
        val amount = try {
            BigDecimal(tokens[1])
        } catch (e: Exception) {
            return null
        }
        val currency = tokens[2]
        return BeancountBalance(date = date, account = account, amount = amount, currency = currency)
    }

    private fun parseOpen(date: LocalDate, line: String): BeancountOpen? {
        val tokens = line.trim().split(Regex("""\s+"""))
        if (tokens.isEmpty()) return null
        val account = tokens[0]
        val currencies = if (tokens.size > 1) tokens.subList(1, tokens.size).filter { it.isNotBlank() } else emptyList()
        return BeancountOpen(date = date, account = account, currencies = currencies)
    }

    private fun extractQuotedStrings(input: String): List<String> {
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var escaping = false

        for (ch in input) {
            if (escaping) {
                sb.append(ch)
                escaping = false
            } else if (ch == '\\') {
                escaping = true
            } else if (ch == '"') {
                if (inQuotes) {
                    result.add(sb.toString())
                    sb.clear()
                    inQuotes = false
                } else {
                    inQuotes = true
                }
            } else if (inQuotes) {
                sb.append(ch)
            }
        }
        return result
    }

    private fun stripQuotes(input: String): String {
        val trimmed = input.trim()
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2) {
            return trimmed.substring(1, trimmed.length - 1).replace("\\\"", "\"")
        }
        return trimmed
    }

    private fun splitFirstToken(input: String): Pair<String, String> {
        val trimmed = input.trim()
        val firstSpace = trimmed.indexOfFirst { it.isWhitespace() }
        if (firstSpace == -1) return Pair(trimmed, "")
        return Pair(trimmed.substring(0, firstSpace), trimmed.substring(firstSpace + 1).trim())
    }

    private class MutableTransaction(
        val date: LocalDate,
        val flag: String,
        val payee: String,
        val narration: String,
        val tags: MutableSet<String>,
        val links: MutableSet<String>,
        val metadata: MutableMap<String, String>,
        val postings: MutableList<MutablePosting>
    ) {
        fun toImmutable(): BeancountTransaction = BeancountTransaction(
            date = date,
            flag = flag,
            payee = payee,
            narration = narration,
            tags = tags.toSet(),
            links = links.toSet(),
            metadata = metadata.toMap(),
            postings = postings.map { it.toImmutable() }
        )
    }

    private class MutablePosting(
        val account: String,
        val amount: BigDecimal?,
        val currency: String?,
        val metadata: MutableMap<String, String> = mutableMapOf()
    ) {
        fun toImmutable(): BeancountPosting = BeancountPosting(
            account = account,
            amount = amount,
            currency = currency,
            metadata = metadata.toMap()
        )
    }
}
