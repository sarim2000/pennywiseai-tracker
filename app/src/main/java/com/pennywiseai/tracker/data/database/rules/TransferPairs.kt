package com.pennywiseai.tracker.data.database.rules

import com.pennywiseai.core.dates.durationUntil
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * A debit and a credit marked as one transfer (#385, #614) stay two rows, each
 * carrying the whole transfer's from/to. Unlike a standalone transfer row, which
 * moves both accounts, each row of a pair is one leg: it moves only its own
 * account, and the pair counts once in a total.
 */
val TransactionEntity.isPairedTransferLeg: Boolean
    get() = transactionType == TransactionType.TRANSFER && transferPairId != null

/**
 * Starts the pair id of a transfer entered by hand between two currencies. The user made one
 * entry, so deleting or restoring either row takes the other along. Two bank messages marked
 * as a pair are separate records and stay apart.
 */
const val ENTERED_PAIR_PREFIX = "entered_"

/**
 * Whether [edited] would part this row from the other half of a transfer entered between two
 * currencies: each half names both accounts and holds its own account's currency, so changing
 * those on one would leave the other account moved by a transfer that no longer names it.
 */
fun TransactionEntity.editPartsEnteredPair(edited: TransactionEntity): Boolean =
    transferPairId?.startsWith(ENTERED_PAIR_PREFIX) == true && transactionType == TransactionType.TRANSFER && (
        edited.transactionType != transactionType || !edited.currency.equals(currency, ignoreCase = true) ||
            edited.fromAccount != fromAccount || edited.toAccount != toAccount ||
            edited.fromBankName != fromBankName || edited.toBankName != toBankName
        )

/** [updated] as a rule may write it over [persisted]: one leg of a linked pair stays a transfer, or the pair splits. */
fun keepTransferLeg(persisted: TransactionEntity, updated: TransactionEntity): TransactionEntity =
    if (persisted.isPairedTransferLeg && updated.transactionType != persisted.transactionType) {
        updated.copy(transactionType = persisted.transactionType)
    } else {
        updated
    }

/** EXPENSE if this row is the transfer's source, INCOME if its destination, else TRANSFER. */
private fun TransactionEntity.ownLegType(): TransactionType {
    val isFrom = accountNumber == fromAccount && (fromBankName == null || bankName == fromBankName)
    val isTo = accountNumber == toAccount && (toBankName == null || bankName == toBankName)
    return when {
        isFrom && !isTo -> TransactionType.EXPENSE
        isTo && !isFrom -> TransactionType.INCOME
        else -> TransactionType.TRANSFER
    }
}

/** The type this row moves its account as: a paired leg is the debit or credit it was. */
fun TransactionEntity.ledgerType(): TransactionType =
    if (isPairedTransferLeg) ownLegType() else transactionType

/**
 * This leg of a marked pair as the expense or income it was before, or null when its
 * accounts no longer say which side it is. It moves its account by the same amount either
 * way ([ledgerType]), so balances stay as they are.
 */
fun TransactionEntity.asUnpaired(): TransactionEntity? =
    if (isPairedTransferLeg) ownLegType().takeIf { it != TransactionType.TRANSFER }?.let(::unpairedAs) else null

private fun TransactionEntity.unpairedAs(type: TransactionType) = copy(
    transactionType = type,
    fromAccount = null,
    toAccount = null,
    fromBankName = null,
    toBankName = null,
    transferPairId = null
)

/**
 * Every row of one pair, unpaired; null when a side can't be told. A row the user already
 * turned into something else keeps its type and only leaves the pair. A leg with no account
 * moves no balance, so its side can come from the other leg.
 */
fun unpairLegs(legs: List<TransactionEntity>): List<TransactionEntity>? {
    val sides = legs.mapNotNull { it.asUnpaired()?.transactionType }.toSet()
    return legs.map { leg ->
        when {
            !leg.isPairedTransferLeg -> leg.copy(transferPairId = null)
            else -> leg.asUnpaired() ?: run {
                if (leg.accountNumber != null) return null
                when (sides.singleOrNull()) {
                    TransactionType.INCOME -> leg.unpairedAs(TransactionType.EXPENSE)
                    TransactionType.EXPENSE -> leg.unpairedAs(TransactionType.INCOME)
                    else -> return null
                }
            }
        }
    }
}

/** Drops the second leg of each pair. The source leg is the one kept: with a fee it's what was sent. */
fun <T> Iterable<T>.countingTransferPairsOnce(row: (T) -> TransactionEntity): List<T> {
    val paired = filter { row(it).isPairedTransferLeg }
    if (paired.isEmpty()) return toList()
    val counted = paired.groupBy { row(it).transferPairId }.values
        .map { legs -> legs.firstOrNull { row(it).ledgerType() != TransactionType.INCOME } ?: legs.first() }
        .toSet()
    return filter { !row(it).isPairedTransferLeg || it in counted }
}

/**
 * Finds the pairs among TRANSFER rows marked before [TransactionEntity.transferPairId]
 * existed, as (source id, destination id). Rows that [lookMarkedTogether] come first:
 * that finds pairs with a fee or a long gap (#614), and keeps a fee pair from taking
 * another pair's equal amount. Then the same amount close in time, for a row edited
 * since. Each pass links the closest dates on a route first, so an older standalone
 * transfer can't take a nearer source's destination.
 *
 * A deleted leg isn't linked: the row left behind still stands for the whole transfer.
 */
fun findUnlinkedTransferPairs(rows: List<TransactionEntity>): List<Pair<Long, Long>> {
    val pairs = mutableListOf<Pair<Long, Long>>()
    rows.filter { it.transactionType == TransactionType.TRANSFER && it.transferPairId == null && !it.isDeleted }
        .groupBy { it.fromAccount to it.toAccount }
        .values
        .forEach { route ->
            val sources = route.filter { it.ownLegType() == TransactionType.EXPENSE }.toMutableSet()
            val destinations = route.filter { it.ownLegType() == TransactionType.INCOME }.toMutableSet()
            fun link(matches: (TransactionEntity, TransactionEntity) -> Boolean) {
                sources.flatMap { source ->
                    destinations.filter { sameBanks(source, it) && matches(source, it) }.map { source to it }
                }.sortedBy { (source, destination) -> dateGap(source, destination) }
                    .forEach { (source, destination) ->
                        if (source in sources && destination in destinations) {
                            sources -= source
                            destinations -= destination
                            pairs += source.id to destination.id
                        }
                    }
            }
            link(::lookMarkedTogether)
            link { source, destination ->
                destination.currency == source.currency && destination.amount.compareTo(source.amount) == 0 &&
                    dateGap(source, destination) <= MATCH_WINDOW
            }
        }
    return pairs
}

/**
 * Marking stamps both rows at once, but so does a bulk edit (a category by merchant),
 * so the stamp alone proves nothing: the rows must also read as one transfer.
 * ponytail: a real pair outside these bounds stays unlinked and counts as it did before.
 */
private fun lookMarkedTogether(source: TransactionEntity, destination: TransactionEntity): Boolean =
    source.updatedAt.durationUntil(destination.updatedAt).absoluteValue <= MARK_WINDOW &&
        dateGap(source, destination) <= MARKED_MAX_GAP &&
        (destination.currency != source.currency || destination.amount <= source.amount)

/**
 * Known banks must agree, but an unknown one matches any. A pair marked before
 * from/to banks existed got them from MIGRATION_63_64, which knows each row's own
 * bank but can leave the other side null: the source reads [A, null] and its
 * destination [null, B].
 */
private fun sameBanks(source: TransactionEntity, destination: TransactionEntity): Boolean =
    bankAgrees(source.fromBankName, destination.fromBankName) && bankAgrees(source.toBankName, destination.toBankName)

private fun bankAgrees(a: String?, b: String?): Boolean = a == null || b == null || a == b

private fun dateGap(source: TransactionEntity, destination: TransactionEntity): Duration =
    source.dateTime.durationUntil(destination.dateTime).absoluteValue

/** Matches the window that suggests a pair ([computeSelfTransferPairs]). */
internal val MATCH_WINDOW: Duration = 60.minutes

/** Marking saves the two rows one after the other, so their updatedAt differs by milliseconds. */
private val MARK_WINDOW: Duration = 1.seconds

/** The longest a bank transfer plausibly takes to arrive. */
private val MARKED_MAX_GAP: Duration = 7.days
