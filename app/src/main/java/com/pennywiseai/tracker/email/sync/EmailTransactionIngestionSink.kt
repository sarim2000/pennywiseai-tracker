package com.pennywiseai.tracker.email.sync

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.email.EmailParserFactory
import com.pennywiseai.parser.core.email.EmailTextExtractor
import com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity
import com.pennywiseai.tracker.data.manager.EmailChannelTag
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import com.pennywiseai.tracker.data.manager.TaughtMessageBooker
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.UnrecognizedSmsRepository
import com.pennywiseai.tracker.domain.smsimport.SmsScanCounts
import com.pennywiseai.tracker.email.model.FetchedEmail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Currency
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production [EmailIngestionSink] bridging fetched emails (Gmail OAuth, IMAP, Email Bridge, Rescan)
 * through `parser-core`'s [EmailParserFactory] using a multi-threaded parse pool (at least 8
 * concurrent workers) and saving sequentially in arrival order via [SmsTransactionProcessor],
 * with taught-template matching and unrecognized financial email capture.
 */
@Singleton
class EmailTransactionIngestionSink @Inject constructor(
    private val smsTransactionProcessor: SmsTransactionProcessor,
    private val unrecognizedSmsRepository: UnrecognizedSmsRepository?,
    private val taughtMessageBooker: TaughtMessageBooker?,
    private val transactionRepository: TransactionRepository?
) : EmailIngestionSink {

    constructor(smsTransactionProcessor: SmsTransactionProcessor) : this(
        smsTransactionProcessor = smsTransactionProcessor,
        unrecognizedSmsRepository = null,
        taughtMessageBooker = null,
        transactionRepository = null
    )

    private sealed interface PreparedEmail {
        val email: FetchedEmail

        data class Parsed(
            override val email: FetchedEmail,
            val parsed: ParsedTransaction,
            val normalizedBody: String,
            val usedBodyDateOnly: Boolean
        ) : PreparedEmail

        data class Unparsed(
            override val email: FetchedEmail,
            val taggedSender: String,
            val displayBody: String,
            val isCandidate: Boolean
        ) : PreparedEmail
    }

    override suspend fun onEmailsFetched(emails: List<FetchedEmail>, forceResync: Boolean): Int =
        onEmailsFetchedDetailed(emails, forceResync = forceResync).acceptedCount

    override suspend fun onEmailsFetchedDetailed(
        emails: List<FetchedEmail>,
        forceResync: Boolean
    ): EmailIngestionSummary {
        val sortedEmails = emails.sortedBy { it.receivedAtMillis }
        if (sortedEmails.isEmpty()) return EmailIngestionSummary()

        val total = sortedEmails.size
        val workerCount = maxOf(MIN_PARSE_WORKERS, Runtime.getRuntime().availableProcessors() - 1)
            .coerceAtMost(total)
        val parsedSlots = AtomicReferenceArray<PreparedEmail?>(total)
        val nextIndex = AtomicInteger(0)

        coroutineScope {
            val workers = (0 until workerCount).map {
                launch(Dispatchers.Default) {
                    while (isActive) {
                        val idx = nextIndex.getAndIncrement()
                        if (idx >= total) break
                        val email = sortedEmails[idx]
                        val result = EmailParserFactory.parseEmailDetailed(
                            subject = email.subject,
                            body = email.bodyText,
                            sender = email.sender,
                            timestamp = email.receivedAtMillis
                        )
                        val parsed = result.transaction
                        if (parsed != null) {
                            val taggedSender = EmailChannelTag.encodeSender(email.sender.ifBlank { parsed.sender })
                            val tagged = parsed.copy(sender = taggedSender)
                            val hash = "email:${md5Hex(email.externalId)}"
                            val finalParsed = tagged.copy(transactionHash = hash)
                            parsedSlots.set(
                                idx,
                                PreparedEmail.Parsed(
                                    email = email,
                                    parsed = finalParsed,
                                    normalizedBody = result.normalizedText.ifBlank { finalParsed.smsBody },
                                    usedBodyDateOnly = result.usedBodyDateOnly
                                )
                            )
                        } else {
                            val extracted = EmailTextExtractor.extract(
                                rawInput = email.bodyText,
                                fallbackSender = email.sender,
                                fallbackSubject = email.subject,
                                fallbackTimestamp = email.receivedAtMillis
                            )
                            val plainBody = result.normalizedText.ifBlank { extracted.plainText }.trim()
                            val cleanSubject = extracted.subject.trim()
                            val displayBody = when {
                                cleanSubject.isNotBlank() && plainBody.isNotBlank() &&
                                    !plainBody.startsWith(cleanSubject, ignoreCase = true) ->
                                    "$cleanSubject\n\n$plainBody"
                                plainBody.isNotBlank() -> plainBody
                                else -> cleanSubject
                            }
                            val rawSender = email.sender.ifBlank { extracted.sender }
                            val taggedSender = EmailChannelTag.encodeSender(rawSender)
                            parsedSlots.set(
                                idx,
                                PreparedEmail.Unparsed(
                                    email = email,
                                    taggedSender = taggedSender,
                                    displayBody = displayBody,
                                    isCandidate = isUnrecognizedEmailCandidate(
                                        sender = rawSender,
                                        subject = cleanSubject,
                                        body = plainBody
                                    )
                                )
                            )
                        }
                    }
                }
            }
            workers.joinAll()
        }

        var accepted = 0
        var saved = 0
        var duplicates = 0
        var excluded = 0
        var unrecognised = 0
        var discarded = 0
        var failed = 0
        var latestTs: Long? = null

        fun noteLatest(ts: Long) {
            if (latestTs == null || ts > latestTs!!) latestTs = ts
        }

        for (i in 0 until total) {
            when (val prepared = parsedSlots.get(i)) {
                null -> discarded++
                is PreparedEmail.Parsed -> {
                    val outcome = try {
                        smsTransactionProcessor.saveParsedTransaction(
                            parsedInput = prepared.parsed,
                            smsBody = prepared.normalizedBody,
                            dateOnlyPrecision = prepared.usedBodyDateOnly,
                            bypassConflictCheck = false,
                            restoreDeleted = forceResync
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        SmsTransactionProcessor.ProcessingResult(success = false, failed = true)
                    }
                    when {
                        outcome.success -> {
                            accepted++
                            saved++
                            noteLatest(prepared.email.receivedAtMillis)
                        }
                        outcome.mergedDuplicate -> {
                            accepted++
                            duplicates++
                            noteLatest(prepared.email.receivedAtMillis)
                        }
                        outcome.reason == "Duplicate transaction" ||
                            outcome.reason == "Transaction was previously deleted" -> {
                            duplicates++
                        }
                        outcome.blockedByRule || outcome.intentionallySkipped -> {
                            excluded++
                        }
                        else -> failed++
                    }
                }
                is PreparedEmail.Unparsed -> {
                    if (prepared.displayBody.isBlank()) {
                        discarded++
                        continue
                    }
                    val autoResult = taughtMessageBooker?.let { booker ->
                        try {
                            booker.autoAdd(
                                sender = prepared.taggedSender,
                                body = prepared.displayBody,
                                timestamp = prepared.email.receivedAtMillis
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                    if (autoResult != null) {
                        when {
                            autoResult.success -> {
                                accepted++
                                saved++
                                noteLatest(prepared.email.receivedAtMillis)
                            }
                            autoResult.mergedDuplicate -> {
                                accepted++
                                duplicates++
                                noteLatest(prepared.email.receivedAtMillis)
                            }
                            autoResult.blockedByRule || autoResult.intentionallySkipped -> excluded++
                            else -> duplicates++
                        }
                        continue
                    }

                    val taughtRead = taughtMessageBooker?.read(
                        sender = prepared.taggedSender,
                        body = prepared.displayBody,
                        timestamp = prepared.email.receivedAtMillis
                    ) != null

                    if (!taughtRead && !prepared.isCandidate) {
                        discarded++
                        continue
                    }

                    val receivedAt = LocalDateTime.ofInstant(
                        Instant.ofEpochMilli(prepared.email.receivedAtMillis),
                        ZoneId.systemDefault()
                    )
                    val alreadyBookedByTaught = if (taughtRead && transactionRepository != null) {
                        transactionRepository.getAnyBySmsAround(
                            prepared.displayBody,
                            prepared.taggedSender,
                            receivedAt,
                            UnrecognizedSmsRepository.REDELIVERY_WINDOW
                        ) != null
                    } else false

                    if (alreadyBookedByTaught) {
                        duplicates++
                        continue
                    }

                    val stored = try {
                        unrecognizedSmsRepository?.insertOrRevive(
                            UnrecognizedSmsEntity(
                                sender = prepared.taggedSender,
                                smsBody = prepared.displayBody,
                                receivedAt = receivedAt
                            )
                        )
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }

                    if (stored) {
                        unrecognised++
                    } else {
                        failed++
                    }
                }
            }
        }

        return EmailIngestionSummary(
            acceptedCount = accepted,
            counts = SmsScanCounts(
                saved = saved,
                duplicates = duplicates,
                excluded = excluded,
                unrecognised = unrecognised,
                discarded = discarded,
                failed = failed
            ),
            latestEmailTimestamp = latestTs
        )
    }

    private fun md5Hex(input: String): String {
        val digest = java.security.MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MIN_PARSE_WORKERS = 8

        private val ISO_CURRENCY_CODES: Set<String> by lazy {
            Currency.getAvailableCurrencies().mapTo(HashSet()) { it.currencyCode }
        }
        private val AMOUNT_NEAR_SYMBOL = Regex("""[€$£₹]\s?\.?\d|\d[\d.,]*\s?[€$£₹]|\bRs\.?\s?\d""", RegexOption.IGNORE_CASE)
        private val AMOUNT_NEAR_CODE = Regex("""\b([A-Z]{3})\s?\.?\d|\d[\d.,]*\s?([A-Z]{3})\b""")
        private val FINANCE_KEYWORD = Regex(
            """\b(debited|credited|spent|paid|payment|transaction|txn|purchase|charged|withdrawn|deposited|transferred|transfer|received|upi|neft|imps|rtgs|card|a/c|acct|account|bank|wallet|refund|emi|autopay|mandate|invoice|receipt)\b""",
            RegexOption.IGNORE_CASE
        )
        private val OTP_KEYWORD = Regex("""\b(otp|one[\s-]time\s+password|verification\s+code|security\s+code|login\s+code)\b""", RegexOption.IGNORE_CASE)

        internal fun isUnrecognizedEmailCandidate(sender: String, subject: String, body: String): Boolean {
            val combined = buildString {
                if (subject.isNotBlank()) append(subject).append('\n')
                append(body)
            }
            if (combined.isBlank()) return false
            val hasAmount = AMOUNT_NEAR_SYMBOL.containsMatchIn(combined) ||
                AMOUNT_NEAR_CODE.findAll(combined).any { m ->
                    m.groupValues[1].ifEmpty { m.groupValues[2] } in ISO_CURRENCY_CODES
                }
            if (!hasAmount) return false
            val hasFinanceKeyword = FINANCE_KEYWORD.containsMatchIn(combined)
            if (OTP_KEYWORD.containsMatchIn(combined) && !hasFinanceKeyword) return false
            return hasFinanceKeyword || EmailParserFactory.isSupportedSender(sender)
        }
    }
}
