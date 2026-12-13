package com.pennywiseai.tracker.email.sync

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.email.EmailParserFactory
import com.pennywiseai.tracker.data.manager.EmailChannelTag
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import com.pennywiseai.tracker.email.model.FetchedEmail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production [EmailIngestionSink] bridging fetched emails (Gmail OAuth, IMAP, Email Bridge, Rescan)
 * through `parser-core`'s [EmailParserFactory] using a multi-threaded parse pool (at least 4
 * concurrent workers) and saving sequentially in arrival order via [SmsTransactionProcessor].
 */
@Singleton
class EmailTransactionIngestionSink @Inject constructor(
    private val smsTransactionProcessor: SmsTransactionProcessor
) : EmailIngestionSink {

    private data class PreparedEmail(
        val parsed: ParsedTransaction,
        val normalizedBody: String,
        val usedBodyDateOnly: Boolean
    )

    override suspend fun onEmailsFetched(emails: List<FetchedEmail>, forceResync: Boolean): Int {
        val sortedEmails = emails.sortedBy { it.receivedAtMillis }
        if (sortedEmails.isEmpty()) return 0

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
                        val parsed = result.transaction ?: continue
                        val taggedSender = EmailChannelTag.encodeSender(email.sender.ifBlank { parsed.sender })
                        val tagged = parsed.copy(sender = taggedSender)
                        val hash = "email:${md5Hex(email.externalId)}"
                        val finalParsed = tagged.copy(transactionHash = hash)
                        parsedSlots.set(
                            idx,
                            PreparedEmail(
                                parsed = finalParsed,
                                normalizedBody = result.normalizedText.ifBlank { finalParsed.smsBody },
                                usedBodyDateOnly = result.usedBodyDateOnly
                            )
                        )
                    }
                }
            }
            workers.joinAll()
        }

        var accepted = 0
        for (i in 0 until total) {
            val prepared = parsedSlots.get(i) ?: continue
            val outcome = smsTransactionProcessor.saveParsedTransaction(
                parsedInput = prepared.parsed,
                smsBody = prepared.normalizedBody,
                dateOnlyPrecision = prepared.usedBodyDateOnly,
                bypassConflictCheck = false,
                restoreDeleted = forceResync
            )
            if (outcome.success || outcome.mergedDuplicate) {
                accepted++
            }
        }
        return accepted
    }

    private fun md5Hex(input: String): String {
        val digest = java.security.MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val MIN_PARSE_WORKERS = 4
    }
}
