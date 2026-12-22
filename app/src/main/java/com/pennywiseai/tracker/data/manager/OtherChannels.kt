package com.pennywiseai.tracker.data.manager

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.email.BankEmailSenders
import com.pennywiseai.tracker.data.notification.BankNotificationConfig
import com.pennywiseai.tracker.data.repository.TransactionRepository
import java.time.Duration

/** Non-SMS channels a bank's charge can also arrive by: (banks, channel aliases, ± minutes). */
private val otherChannels by lazy {
    listOf(
        Triple(BankNotificationConfig.notificationBankNames, BankNotificationConfig.notificationAliases, 2L),
        Triple(BankEmailSenders.bankNames, BankEmailSenders.aliases, 15L),
    )
}

/**
 * Whether [entity]'s charge is already saved from the bank's other channel (SMS vs app
 * notification, SMS vs alert email). The live receiver and the inbox scan both ask this
 * under the lock their insert runs in. Email lags the SMS by minutes, so its window is
 * wider; a row with the same reference number is the same charge up to a day apart.
 * Deleted rows count: a charge the user deleted must not return by the other channel.
 */
internal suspend fun TransactionRepository.isBookedByOtherChannel(
    entity: TransactionEntity,
    resolveAccount: (ParsedTransaction) -> ParsedTransaction,
): Boolean = otherChannels.any { (bankNames, aliases, minutes) ->
    if (entity.bankName !in bankNames) return@any false
    val window = if (entity.reference.isNullOrBlank()) minutes else 24 * 60L
    val nearby = getTransactionByAmountAndDateIncludingDeleted(
        entity.amount,
        entity.dateTime.minusMinutes(window),
        entity.dateTime.plusMinutes(window)
    ).filter {
        it.reference == entity.reference || Duration.between(it.dateTime, entity.dateTime).abs().toMinutes() <= minutes
    }
    TransactionDeduplication.isBookedByOtherChannel(entity, nearby, aliases, resolveAccount)
}
