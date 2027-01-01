package com.pennywiseai.tracker.data.manager

import android.util.Log
import com.pennywiseai.parser.core.MessageTemplates
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity
import com.pennywiseai.tracker.data.email.BankEmailSenders
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.LearnedSendersStore
import com.pennywiseai.tracker.data.preferences.TaughtSenderAutoAddStore
import com.pennywiseai.tracker.data.preferences.TaughtTemplatesStore
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.data.repository.UnrecognizedSmsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reads a message with the templates the user taught, and books it when they confirm (#279).
 *
 * Booking goes through [SmsTransactionProcessor.saveParsedTransaction], the same path a bank
 * parser takes: the row keeps the SMS as its identity, so a rescan or a parser added later
 * can't book it twice, and ignored accounts, blocking rules and duplicates all still apply.
 */
@Singleton
class TaughtMessageBooker @Inject constructor(
    private val processor: SmsTransactionProcessor,
    private val templates: TaughtTemplatesStore,
    private val learnedSenders: LearnedSendersStore,
    private val unrecognizedSms: UnrecognizedSmsRepository,
    private val cards: CardRepository,
    private val ignoredAccounts: IgnoredAccountsStore,
    private val autoAddStore: TaughtSenderAutoAddStore
) {
    enum class Outcome {
        /** A new transaction. */
        SAVED,

        /** Nothing to do: already booked, deleted before, or ignored or blocked by the user's own settings. */
        SETTLED,

        /** It couldn't be saved. The message stays where it is so nothing is lost. */
        FAILED
    }

    /**
     * What a taught template reads in this message. A bank parser that reads it always wins, and its
     * messages are booked without asking; only an email from a bank whose format isn't proven yet
     * waits here too, for the user to check.
     */
    fun read(sender: String, body: String, timestamp: Long): ParsedTransaction? {
        if (sender in BankEmailSenders.askFirstAliases) builtInRead(sender, body, timestamp)?.let { return it }
        val forSender = templates.forSender(sender)
        if (forSender.isEmpty() || builtInReads(sender, body, timestamp)) return null
        val parsed = MessageTemplates.matchAny(forSender, body, sender, timestamp) ?: return null
        val account = LearnedSendersStore.accountToUse(learnedSenders.accountFor(sender), parsed.accountLast4, parsed.currency)
            ?: return parsed
        return parsed.copy(bankName = account.bankName, accountLast4 = account.accountLast4)
    }

    /** Whether the user ignored the account [parsed] moves, including the account behind a known card (#826). */
    suspend fun isIgnored(parsed: ParsedTransaction): Boolean {
        val linked = parsed.accountLast4?.let { cards.getCard(parsed.bankName, it)?.accountLast4 }
        return ignoredAccounts.isIgnored(parsed.bankName, parsed.accountLast4, linked)
    }

    /** A sender the user taught sent money wording no template fits: it may have changed its format. */
    fun formatChanged(sender: String, body: String, timestamp: Long): Boolean =
        templates.forSender(sender).isNotEmpty() &&
            read(sender, body, timestamp) == null &&
            !builtInReads(sender, body, timestamp) &&
            MessageTemplates.looksLikeMoney(sender, body)

    /**
     * Books [parsed]. Whatever the outcome short of failure, its message stops being offered.
     *
     * Identical text at a later time (the same coffee, tomorrow) is a new payment, so the save
     * looks for this SMS by time as well. The inbox and the receiver stamp one SMS seconds apart,
     * so "the same time" is a window, checked under the save lock.
     */
    suspend fun book(parsed: ParsedTransaction): Outcome {
        val result = save(parsed)
        if (result.failed) return Outcome.FAILED
        settle(parsed)
        return if (result.success) Outcome.SAVED else Outcome.SETTLED
    }

    private suspend fun save(parsed: ParsedTransaction): SmsTransactionProcessor.ProcessingResult {
        // Digits of a card the app knows move its linked account, and ignoring that account covers them.
        val isCard = parsed.accountLast4?.let { cards.getCard(parsed.bankName, it) } != null
        return processor.saveParsedTransaction(
            parsed.copy(
                transactionHash = "$HASH_PREFIX${parsed.generateTransactionId()}_${parsed.timestamp}",
                isFromCard = isCard || parsed.isFromCard
            ),
            parsed.smsBody,
            sameEventWindow = UnrecognizedSmsRepository.REDELIVERY_WINDOW
        )
    }

    private suspend fun settle(parsed: ParsedTransaction) = unrecognizedSms.settle(
        parsed.sender,
        parsed.smsBody,
        LocalDateTime.ofInstant(Instant.ofEpochMilli(parsed.timestamp), ZoneId.systemDefault())
    )

    /**
     * Adds a message on its own, for a sender the user switched automatic adding on for, through the
     * same save as a confirmed one: duplicates, ignored accounts, blocking and category rules apply.
     *
     * Null means nothing was decided and the caller offers the message as usual: the switch is off,
     * the message is older than the switch, text from this sender was seen before, no template reads
     * it, or saving failed. A result means the message is dealt with: saved, or skipped on purpose
     * (duplicate, deleted before, ignored account, blocked by one of the user's rules). Never counts as a confirmation.
     */
    suspend fun autoAdd(sender: String, body: String, timestamp: Long): SmsTransactionProcessor.ProcessingResult? {
        val since = autoAddStore.onSince(LearnedSendersStore.normalize(sender)) ?: return null
        if (timestamp < since) return null
        // Any row for this text, waiting, settled or dismissed, means it was seen: a redelivery, a
        // re-post, or text the user dismissed. Identical text later is also caught, and is offered
        // as a suggestion rather than risk booking one payment twice.
        // A lookup that fails counts as seen: nothing is added on its own without knowing.
        if (attempt { unrecognizedSms.find(sender, body) == null } != true) return null
        val parsed = read(sender, body, timestamp) ?: return null
        val result = attempt { save(parsed) } ?: return null
        if (result.failed || (!result.success && !result.intentionallySkipped && !result.blockedByRule)) return null
        // Saved or settled already; a failure to hide the waiting row mustn't offer it again.
        attempt { settle(parsed) }
        return result
    }

    /** Whether [parsed] is already saved, from the bank's SMS for one. */
    suspend fun isBooked(parsed: ParsedTransaction): Boolean = attempt { processor.isBookedElsewhere(parsed) } == true

    /** Stops offering emails whose payment has since been saved from the bank's SMS. */
    suspend fun settleBookedEmails() {
        attempt { unrecognizedSms.getAllVisible().first() }.orEmpty()
            .filter { it.sender in BankEmailSenders.askFirstAliases }
            .forEach { sms ->
                val parsed = read(sms.sender, sms.smsBody, sms.receivedAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
                if (parsed != null && isBooked(parsed)) attempt { settle(parsed) }
            }
    }

    /** Books a waiting message. */
    suspend fun bookWaiting(unrecognizedSmsId: Long): Outcome {
        val sms = unrecognizedSms.getById(unrecognizedSmsId) ?: return Outcome.SETTLED
        if (sms.isDeleted) return Outcome.SETTLED
        return bookMessage(sms.sender, sms.smsBody, sms.receivedAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
    }

    /**
     * Reads a message afresh, so it reflects the templates as they are now, and books it.
     * If that fails it waits in the list for Add to retry: one picked from the inbox has no row yet.
     */
    suspend fun bookMessage(sender: String, body: String, timestamp: Long): Outcome {
        val outcome = attempt { read(sender, body, timestamp)?.let { book(it) } } ?: Outcome.FAILED
        // A message the user confirmed, read by their template, counts toward offering automatic adding.
        if (outcome == Outcome.SAVED) attempt { autoAddStore.recordConfirmation(LearnedSendersStore.normalize(sender)) }
        if (outcome == Outcome.FAILED) {
            attempt {
                unrecognizedSms.insertOrRevive(
                    UnrecognizedSmsEntity(
                        sender = sender,
                        smsBody = body,
                        receivedAt = LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), ZoneId.systemDefault())
                    )
                )
            }
        }
        return outcome
    }

    /** A database error here is a booking that failed, not a crash of the screen that asked for it. */
    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Couldn't book a taught message", e)
        null
    }

    private fun builtInReads(sender: String, body: String, timestamp: Long): Boolean =
        builtInRead(sender, body, timestamp) != null

    private fun builtInRead(sender: String, body: String, timestamp: Long): ParsedTransaction? =
        BankParserFactory.getParsers(sender).firstNotNullOfOrNull { it.parse(body, sender, timestamp) }

    private companion object {
        const val TAG = "TaughtMessageBooker"

        /**
         * Marks a row "Rebuild from scratch" must keep. A rebuild deletes what the inbox can
         * bring back, and a taught message only comes back if the user confirms it again.
         * Spelled out in TransactionDao.getRebuildableSmsTransactions.
         */
        const val HASH_PREFIX = "taught_"
    }
}
