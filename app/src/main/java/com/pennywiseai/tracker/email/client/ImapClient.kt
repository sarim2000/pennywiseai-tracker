package com.pennywiseai.tracker.email.client

import com.pennywiseai.parser.core.email.EmailParserFactory
import com.pennywiseai.parser.core.email.EmailTextExtractor
import com.pennywiseai.tracker.email.model.EmailFetchBatch
import com.pennywiseai.tracker.email.model.EmailSourceChannel
import com.pennywiseai.tracker.email.model.FetchedEmail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.net.Socket
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.SocketFactory
import javax.net.ssl.SSLSocketFactory

data class ImapFolderStatus(
    val uidValidity: Long,
    val uidNext: Long?
)

/**
 * Lightweight, zero-dependency IMAPS (IMAP over TLS) client using [SocketFactory]
 * (defaults to [SSLSocketFactory.getDefault]). Uses `EXAMINE INBOX` and `BODY.PEEK`
 * so checking mail never marks messages as read.
 */
@Singleton
class ImapClient @Inject constructor() {

    internal var socketFactoryProvider: () -> SocketFactory = { SSLSocketFactory.getDefault() }
    internal var senderFiltersProvider: () -> List<String> = { EmailParserFactory.getSupportedSenderFilters() }

    suspend fun verifyCredentials(
        host: String,
        port: Int,
        email: String,
        password: String
    ): Result<ImapFolderStatus> = withContext(Dispatchers.IO) {
        runCatching {
            openSession(host, port, email, password).use { session ->
                session.examineInbox()
            }
        }
    }

    suspend fun fetchNewMessages(
        host: String,
        port: Int,
        email: String,
        password: String,
        lastUidValidity: Long?,
        lastUid: Long?
    ): Result<EmailFetchBatch> = withContext(Dispatchers.IO) {
        runCatching {
            openSession(host, port, email, password).use { session ->
                val status = session.examineInbox()
                val validityChanged = lastUidValidity != null && lastUidValidity != status.uidValidity
                val isIncremental = !validityChanged && lastUidValidity == status.uidValidity && lastUid != null && lastUid > 0L

                val senderFilters = senderFiltersProvider()
                val targetUids: List<Long> = when {
                    senderFilters.isEmpty() -> emptyList()
                    isIncremental -> {
                        if (status.uidNext != null && status.uidNext <= lastUid + 1L) {
                            emptyList()
                        } else {
                            session.uidSearchRangeFromSenders(startUid = lastUid + 1L, senderFilters = senderFilters)
                        }
                    }
                    else -> {
                        session.uidSearchSenders(senderFilters).takeLast(INITIAL_UID_LIMIT)
                    }
                }

                if (targetUids.isEmpty()) {
                    val highestUid = maxOf(lastUid ?: 0L, (status.uidNext ?: 1L) - 1L).takeIf { it > 0L }
                    return@runCatching EmailFetchBatch(
                        emails = emptyList(),
                        uidValidity = status.uidValidity,
                        lastUid = highestUid,
                        resetOccurred = validityChanged
                    )
                }

                val cappedUids = targetUids.takeLast(MAX_UIDS_PER_SYNC)
                val fetched = session.uidFetchMessages(cappedUids, status.uidValidity)
                    .filter { senderMatchesFilters(it.sender, senderFilters) }
                val trailingAdvance = if (cappedUids.size == targetUids.size) {
                    (status.uidNext ?: 1L) - 1L
                } else {
                    0L
                }
                val maxSeenUid = maxOf(lastUid ?: 0L, cappedUids.max(), trailingAdvance)
                EmailFetchBatch(
                    emails = fetched,
                    uidValidity = status.uidValidity,
                    lastUid = maxSeenUid,
                    resetOccurred = validityChanged
                )
            }
        }
    }

    suspend fun rescanMessages(
        host: String,
        port: Int,
        email: String,
        password: String,
        sinceMillis: Long?,
        onProgress: suspend (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<EmailFetchBatch> = executeRescan(
        host = host,
        port = port,
        email = email,
        password = password,
        sinceMillis = sinceMillis,
        allSenders = false,
        onProgress = onProgress
    )

    suspend fun rescanAllInboxMessages(
        host: String,
        port: Int,
        email: String,
        password: String,
        sinceMillis: Long?,
        onProgress: suspend (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<EmailFetchBatch> = executeRescan(
        host = host,
        port = port,
        email = email,
        password = password,
        sinceMillis = sinceMillis,
        allSenders = true,
        onProgress = onProgress
    )

    private suspend fun executeRescan(
        host: String,
        port: Int,
        email: String,
        password: String,
        sinceMillis: Long?,
        allSenders: Boolean,
        onProgress: suspend (processed: Int, total: Int) -> Unit
    ): Result<EmailFetchBatch> = withContext(Dispatchers.IO) {
        runCatching {
            openSession(host, port, email, password).use { session ->
                val status = session.examineInbox()
                val senderFilters = if (allSenders) emptyList() else senderFiltersProvider()
                val targetUids = when {
                    allSenders -> session.uidSearchSinceAll(sinceMillis).takeLast(ALL_SENDERS_MAX_RESCAN_UIDS)
                    senderFilters.isEmpty() -> emptyList()
                    else -> session.uidSearchSinceFromSenders(sinceMillis, senderFilters).takeLast(MAX_RESCAN_UIDS)
                }

                val total = targetUids.size
                onProgress(0, total)
                if (targetUids.isEmpty()) {
                    val highestUid = (status.uidNext ?: 1L) - 1L
                    return@runCatching EmailFetchBatch(
                        emails = emptyList(),
                        uidValidity = status.uidValidity,
                        lastUid = highestUid.takeIf { it > 0L },
                        resetOccurred = true
                    )
                }

                val fetched = mutableListOf<FetchedEmail>()
                var processed = 0
                targetUids.chunked(RESCAN_BATCH_SIZE).forEach { chunk ->
                    val batch = session.uidFetchMessages(chunk, status.uidValidity)
                    fetched += if (allSenders) batch else batch.filter { senderMatchesFilters(it.sender, senderFilters) }
                    processed += chunk.size
                    onProgress(processed, total)
                }
                EmailFetchBatch(
                    emails = fetched,
                    uidValidity = status.uidValidity,
                    lastUid = targetUids.max(),
                    resetOccurred = true
                )
            }
        }
    }

    internal fun openSession(
        host: String,
        port: Int,
        email: String,
        password: String,
        soTimeoutMs: Int = COMMAND_TIMEOUT_MS
    ): ImapSession {
        val socket = socketFactoryProvider().createSocket(host.trim(), port).apply {
            soTimeout = soTimeoutMs
        }
        return ImapSession(socket).apply {
            readGreeting()
            login(email.trim(), password)
        }
    }

    internal class ImapSession(
        private val socket: Socket
    ) : Closeable {
        private val input = BufferedInputStream(socket.getInputStream())
        private val output: OutputStream = socket.getOutputStream()
        private var tagCounter = 0

        fun readGreeting() {
            val line = readRawLine() ?: throw IllegalStateException("IMAP server closed connection before greeting")
            if (!line.startsWith("* OK", ignoreCase = true) && !line.startsWith("* PREAUTH", ignoreCase = true)) {
                throw IllegalStateException("Unexpected IMAP greeting: $line")
            }
        }

        fun login(email: String, password: String) {
            val res = runCommand("LOGIN ${quoteImap(email)} ${quoteImap(password)}")
            if (!res.isOk) {
                throw IllegalStateException("IMAP login failed: ${res.statusLine}")
            }
        }

        fun examineInbox(): ImapFolderStatus {
            val res = runCommand("EXAMINE INBOX")
            if (!res.isOk) {
                throw IllegalStateException("Failed to examine INBOX: ${res.statusLine}")
            }
            var uidValidity: Long? = null
            var uidNext: Long? = null
            for (item in res.untagged) {
                val text = item.line
                UID_VALIDITY_REGEX.find(text)?.groupValues?.get(1)?.toLongOrNull()?.let { uidValidity = it }
                UID_NEXT_REGEX.find(text)?.groupValues?.get(1)?.toLongOrNull()?.let { uidNext = it }
            }
            return ImapFolderStatus(
                uidValidity = uidValidity ?: 1L,
                uidNext = uidNext
            )
        }

        fun uidSearchSenders(senderFilters: List<String>): List<Long> {
            val fromClause = buildImapFromClause(senderFilters) ?: return emptyList()
            val res = runCommand("UID SEARCH $fromClause")
            if (!res.isOk) return emptyList()
            return parseSearchUids(res.untagged)
        }

        fun uidSearchRangeFromSenders(startUid: Long, senderFilters: List<String>): List<Long> {
            val fromClause = buildImapFromClause(senderFilters) ?: return emptyList()
            val res = runCommand("UID SEARCH UID $startUid:* $fromClause")
            if (!res.isOk) return emptyList()
            return parseSearchUids(res.untagged).filter { it >= startUid }
        }

        fun uidSearchSinceFromSenders(sinceMillis: Long?, senderFilters: List<String>): List<Long> {
            val fromClause = buildImapFromClause(senderFilters) ?: return emptyList()
            val command = if (sinceMillis != null) {
                val date = Instant.ofEpochMilli(sinceMillis)
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(IMAP_SEARCH_DATE_FORMAT)
                "UID SEARCH SINCE $date $fromClause"
            } else {
                "UID SEARCH $fromClause"
            }
            val res = runCommand(command)
            if (!res.isOk) return emptyList()
            return parseSearchUids(res.untagged)
        }

        fun uidSearchSinceAll(sinceMillis: Long?): List<Long> {
            val command = if (sinceMillis != null) {
                val date = Instant.ofEpochMilli(sinceMillis)
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(IMAP_SEARCH_DATE_FORMAT)
                "UID SEARCH SINCE $date"
            } else {
                "UID SEARCH ALL"
            }
            val res = runCommand(command)
            if (!res.isOk) return emptyList()
            return parseSearchUids(res.untagged)
        }

        fun uidFetchMessages(uids: List<Long>, uidValidity: Long): List<FetchedEmail> {
            if (uids.isEmpty()) return emptyList()
            val uidSet = uids.joinToString(",")
            val res = runCommand(
                "UID FETCH $uidSet (UID INTERNALDATE BODY.PEEK[HEADER.FIELDS (FROM SUBJECT DATE CONTENT-TYPE CONTENT-TRANSFER-ENCODING)] BODY.PEEK[TEXT]<0.$MAX_BODY_BYTES>)"
            )
            if (!res.isOk) {
                throw IllegalStateException("IMAP UID FETCH failed: ${res.statusLine}")
            }
            return res.untagged.mapNotNull { item ->
                parseFetchItem(item, uidValidity)
            }
        }

        fun noop(): Boolean {
            val res = runCommand("NOOP")
            return res.isOk
        }

        /**
         * Enters RFC 2177 IDLE and blocks until either:
         * - the server notifies `* N EXISTS`, returning `true`
         * - [renewIntervalMs] elapses cleanly (`DONE` + `NOOP` refresh), returning `false`
         * - [shouldStop] becomes true, returning `false`
         */
        fun awaitIdleEvent(
            renewIntervalMs: Long = IDLE_RENEW_INTERVAL_MS,
            shouldStop: () -> Boolean
        ): Boolean {
            val tag = nextTag()
            writeLine("$tag IDLE")
            val continuation = readRawLine()
                ?: throw IllegalStateException("IMAP closed during IDLE")
            if (!continuation.startsWith("+")) {
                throw IllegalStateException("IMAP IDLE rejected: $continuation")
            }

            val previousTimeout = socket.soTimeout
            var mailArrived = false
            val startedAt = System.currentTimeMillis()
            try {
                socket.soTimeout = IDLE_POLL_SLICE_MS
                while (!shouldStop()) {
                    if (System.currentTimeMillis() - startedAt >= renewIntervalMs) {
                        break
                    }
                    val line = try {
                        readRawLine()
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    } ?: throw IllegalStateException("IMAP IDLE connection dropped")

                    if (EXISTS_REGEX.containsMatchIn(line)) {
                        mailArrived = true
                        break
                    }
                    if (line.startsWith("$tag ")) {
                        break
                    }
                }
            } finally {
                socket.soTimeout = previousTimeout
                runCatching {
                    writeLine("DONE")
                    drainUntilTag(tag)
                }
            }
            return mailArrived
        }

        private fun parseSearchUids(untagged: List<ImapResponseLine>): List<Long> {
            val result = mutableListOf<Long>()
            for (item in untagged) {
                if (item.line.startsWith("* SEARCH", ignoreCase = true)) {
                    item.line.substringAfter("* SEARCH", "")
                        .trim()
                        .split(Regex("\\s+"))
                        .mapNotNull { it.toLongOrNull() }
                        .forEach { result.add(it) }
                }
            }
            return result.sorted()
        }

        private fun parseFetchItem(item: ImapResponseLine, uidValidity: Long): FetchedEmail? {
            if (!item.line.contains("FETCH", ignoreCase = true)) return null
            val uid = UID_IN_FETCH_REGEX.find(item.line)?.groupValues?.get(1)?.toLongOrNull() ?: return null
            val dateStr = INTERNALDATE_REGEX.find(item.line)?.groupValues?.get(1)
            val receivedAt = parseImapDate(dateStr)

            val headerText = item.literals.getOrNull(0).orEmpty()
            val bodyRaw = item.literals.getOrNull(1).orEmpty()

            val headers = parseHeaders(headerText)
            val sender = decodeMimeHeader(headers["from"].orEmpty())
            val subject = decodeMimeHeader(headers["subject"].orEmpty())
            val normalizedText = com.pennywiseai.parser.core.email.EmailTextExtractor.extract(
                rawInput = "${headerText.trim()}\r\n\r\n${bodyRaw.trim()}",
                fallbackSender = sender,
                fallbackSubject = subject,
                fallbackTimestamp = receivedAt
            ).plainText

            return FetchedEmail(
                externalId = "imap:$uidValidity:$uid",
                sourceChannel = EmailSourceChannel.IMAP,
                sender = sender,
                subject = subject,
                bodyText = normalizedText.ifBlank { bodyRaw.trim() },
                receivedAtMillis = receivedAt
            )
        }

        private fun runCommand(command: String): ImapCommandResult {
            val tag = nextTag()
            writeLine("$tag $command")
            return drainUntilTag(tag)
        }

        private fun drainUntilTag(tag: String): ImapCommandResult {
            val untagged = mutableListOf<ImapResponseLine>()
            while (true) {
                val firstLine = readRawLine()
                    ?: throw IllegalStateException("IMAP server closed connection")
                if (firstLine.startsWith("$tag ")) {
                    val isOk = firstLine.startsWith("$tag OK", ignoreCase = true)
                    return ImapCommandResult(isOk = isOk, statusLine = firstLine, untagged = untagged)
                }
                val literals = mutableListOf<String>()
                val combinedLine = StringBuilder(firstLine)
                var currentLine = firstLine
                while (true) {
                    val literalMatch = LITERAL_END_REGEX.find(currentLine) ?: break
                    val byteCount = literalMatch.groupValues[1].toIntOrNull() ?: break
                    val literalBytes = readExactBytes(byteCount)
                    literals.add(String(literalBytes, Charsets.UTF_8))
                    val continuation = readRawLine() ?: break
                    combinedLine.append('\n').append(continuation)
                    currentLine = continuation
                }
                untagged.add(ImapResponseLine(combinedLine.toString(), literals))
            }
        }

        private fun nextTag(): String = "A${++tagCounter}"

        private fun writeLine(line: String) {
            output.write((line + "\r\n").toByteArray(Charsets.UTF_8))
            output.flush()
        }

        private fun readRawLine(): String? {
            val buffer = ByteArrayOutputStream()
            var sawAny = false
            while (true) {
                val b = input.read()
                if (b == -1) {
                    return if (sawAny) String(buffer.toByteArray(), Charsets.UTF_8) else null
                }
                sawAny = true
                if (b == '\n'.code) {
                    val bytes = buffer.toByteArray()
                    val len = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, Charsets.UTF_8)
                }
                buffer.write(b)
            }
        }

        private fun readExactBytes(count: Int): ByteArray {
            val result = ByteArray(count)
            var offset = 0
            while (offset < count) {
                val read = input.read(result, offset, count - offset)
                if (read == -1) break
                offset += read
            }
            return if (offset == count) result else result.copyOf(offset)
        }

        override fun close() {
            runCatching { writeLine("${nextTag()} LOGOUT") }
            runCatching { socket.close() }
        }
    }

    internal data class ImapResponseLine(
        val line: String,
        val literals: List<String>
    )

    internal data class ImapCommandResult(
        val isOk: Boolean,
        val statusLine: String,
        val untagged: List<ImapResponseLine>
    )

    companion object {
        private const val COMMAND_TIMEOUT_MS = 30_000
        private const val IDLE_POLL_SLICE_MS = 5_000
        private const val IDLE_RENEW_INTERVAL_MS = 18 * 60_000L
        private const val INITIAL_UID_LIMIT = 10
        private const val MAX_UIDS_PER_SYNC = 40
        private const val MAX_RESCAN_UIDS = 500
        private const val ALL_SENDERS_MAX_RESCAN_UIDS = 1000
        private const val RESCAN_BATCH_SIZE = 20
        private const val MAX_BODY_BYTES = 16_384

        private val LITERAL_END_REGEX = Regex("""\{(\d+)\}$""")
        private val UID_VALIDITY_REGEX = Regex("""UIDVALIDITY\s+(\d+)""", RegexOption.IGNORE_CASE)
        private val UID_NEXT_REGEX = Regex("""UIDNEXT\s+(\d+)""", RegexOption.IGNORE_CASE)
        private val UID_IN_FETCH_REGEX = Regex("""\bUID\s+(\d+)""", RegexOption.IGNORE_CASE)
        private val INTERNALDATE_REGEX = Regex("""INTERNALDATE\s+"([^"]+)"""", RegexOption.IGNORE_CASE)
        private val EXISTS_REGEX = Regex("""^\*\s+\d+\s+EXISTS\b""", RegexOption.IGNORE_CASE)
        private val ENCODED_WORD_REGEX = Regex("""=\?([^?]+)\?([BQ])\?([^?]+)\?=""", RegexOption.IGNORE_CASE)
        private val IMAP_DATE_FORMAT = DateTimeFormatter.ofPattern("d-MMM-yyyy HH:mm:ss Z", Locale.US)
        private val IMAP_SEARCH_DATE_FORMAT = DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.US)

        internal fun quoteImap(value: String): String {
            val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
            return "\"$escaped\""
        }

        /**
         * Builds an RFC 3501 prefix-notation `OR` tree matching `FROM` for any supported sender
         * pattern so IMAP never runs `UID SEARCH ALL`.
         */
        internal fun buildImapFromClause(senderFilters: List<String>): String? {
            val normalized = senderFilters.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (normalized.isEmpty()) return null
            return normalized
                .map { "FROM ${quoteImap(it)}" }
                .reduceRight { clause, acc -> "OR $clause $acc" }
        }

        internal fun senderMatchesFilters(sender: String, senderFilters: List<String>): Boolean {
            if (sender.isBlank()) return false
            val decoded = EmailTextExtractor.decodeRfc2047(sender).trim().lowercase()
            return senderFilters.any { filter ->
                val normFilter = filter.trim().lowercase()
                normFilter.isNotEmpty() && decoded.contains(normFilter)
            }
        }

        internal fun parseHeaders(raw: String): Map<String, String> {
            val map = linkedMapOf<String, String>()
            var currentKey: String? = null
            raw.replace("\r\n", "\n").lines().forEach { line ->
                if (line.startsWith(" ") || line.startsWith("\t")) {
                    currentKey?.let { k -> map[k] = (map[k].orEmpty() + " " + line.trim()).trim() }
                } else {
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        val key = line.substring(0, idx).trim().lowercase()
                        val value = line.substring(idx + 1).trim()
                        map[key] = value
                        currentKey = key
                    }
                }
            }
            return map
        }

        internal fun decodeMimeHeader(input: String): String {
            if (!input.contains("=?")) return input.trim()
            return ENCODED_WORD_REGEX.replace(input) { match ->
                val charsetName = match.groupValues[1]
                val encoding = match.groupValues[2].uppercase()
                val payload = match.groupValues[3]
                val charset = runCatching { charset(charsetName) }.getOrDefault(Charsets.UTF_8)
                when (encoding) {
                    "B" -> runCatching {
                        String(Base64.getDecoder().decode(payload), charset)
                    }.getOrDefault(match.value)
                    "Q" -> decodeQuotedPrintable(payload.replace('_', ' '), charset)
                    else -> match.value
                }
            }.trim()
        }

        private fun decodeQuotedPrintable(input: String, charset: java.nio.charset.Charset): String {
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < input.length) {
                val c = input[i]
                if (c == '=' && i + 2 < input.length) {
                    val hex = input.substring(i + 1, i + 3).toIntOrNull(16)
                    if (hex != null) {
                        out.write(hex)
                        i += 3
                        continue
                    }
                }
                out.write(c.code)
                i++
            }
            return String(out.toByteArray(), charset)
        }

        internal fun parseImapDate(raw: String?): Long {
            if (raw.isNullOrBlank()) return System.currentTimeMillis()
            return runCatching {
                ZonedDateTime.parse(raw.trim(), IMAP_DATE_FORMAT).toInstant().toEpochMilli()
            }.getOrElse {
                runCatching { Instant.parse(raw.trim()).toEpochMilli() }
                    .getOrDefault(System.currentTimeMillis())
            }
        }
    }
}
