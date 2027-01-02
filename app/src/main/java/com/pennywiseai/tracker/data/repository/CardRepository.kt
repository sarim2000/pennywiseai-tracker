package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.CardDao
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.TransactionType
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CardRepository @Inject constructor(
    private val cardDao: CardDao
) {
    suspend fun updateCard(card: CardEntity) {
        cardDao.updateCard(card.copy(updatedAt = LocalDateTime.now()))
    }

    suspend fun deleteCard(card: CardEntity) {
        cardDao.deleteCard(card)
    }

    suspend fun deleteCard(cardId: Long) {
        val card = cardDao.getCardById(cardId)
        if (card != null) {
            cardDao.deleteCard(card)
        }
    }

    suspend fun getCard(bankName: String, cardLast4: String): CardEntity? {
        return cardDao.getCard(bankName, cardLast4)
    }

    suspend fun getCardById(cardId: Long): CardEntity? {
        return cardDao.getCardById(cardId)
    }

    suspend fun findOrCreateCard(
        cardLast4: String,
        bankName: String,
        isCredit: Boolean = false
    ): CardEntity {
        val existingCard = cardDao.getCard(bankName, cardLast4)
        if (existingCard != null) {
            // Upgrade DEBIT → CREDIT if we now know it's a credit card
            if (isCredit && existingCard.cardType == CardType.DEBIT) {
                val upgraded = existingCard.copy(
                    cardType = CardType.CREDIT,
                    updatedAt = LocalDateTime.now()
                )
                cardDao.updateCard(upgraded)
                return upgraded
            }
            return existingCard
        }

        // Create new card
        val newCard = CardEntity(
            cardLast4 = cardLast4,
            cardType = if (isCredit) CardType.CREDIT else CardType.DEBIT,
            bankName = bankName,
            accountLast4 = null // Never self-reference - cards start unlinked
        )

        val id = cardDao.insertCard(newCard)
        return newCard.copy(id = id)
    }

    fun getAllCards(): Flow<List<CardEntity>> {
        return cardDao.getAllCards()
    }

    suspend fun linkCardToAccount(cardId: Long, accountLast4: String?) {
        cardDao.linkCardToAccount(cardId, accountLast4)
    }

    suspend fun unlinkCard(cardId: Long) {
        cardDao.linkCardToAccount(cardId, null)
    }

    /**
     * Updates the last known balance for a card from a transaction.
     * This is used to track balance for unlinked cards.
     */
    suspend fun updateCardBalance(
        cardId: Long,
        balance: BigDecimal?,
        source: String?,
        date: LocalDateTime = LocalDateTime.now()
    ) {
        val card = cardDao.getCardById(cardId)
        android.util.Log.d("CardRepository", """
            Updating balance for card $cardId:
            - Card found: ${card != null}
            - New balance: $balance
            - Previous balance: ${card?.lastBalance}
        """.trimIndent())

        if (card != null) {
            val updatedCard = card.copy(
                lastBalance = balance,
                lastBalanceSource = source?.take(200),  // Limit source length
                lastBalanceDate = date,
                updatedAt = LocalDateTime.now()
            )
            cardDao.updateCard(updatedCard)
            android.util.Log.d("CardRepository", "Card balance updated successfully")
        } else {
            android.util.Log.e("CardRepository", "Card not found for ID: $cardId")
        }
    }
}

/**
 * The card an SMS is from: the stored one, else a new one typed from the SMS. A
 * balance-less SMS (a refund states none) keeps the card's last known balance.
 * Live SMS and the inbox scan both call this, so they agree on the same message.
 * [type] is the SMS's own type, before any rule changed it.
 */
suspend fun CardRepository.cardForSms(
    bankName: String,
    cardLast4: String,
    type: TransactionType,
    smsBody: String,
    balance: BigDecimal?,
    date: LocalDateTime,
): CardEntity {
    val card = getCard(bankName, cardLast4) ?: findOrCreateCard(
        cardLast4 = cardLast4,
        bankName = bankName,
        isCredit = type == TransactionType.CREDIT ||
            (type == TransactionType.INCOME && namesCreditCard(smsBody, cardLast4)),
    )
    if (balance != null) updateCardBalance(card.id, balance, smsBody.take(200), date)
    return card
}

// "Debit/Credit Card 4321", "debit or credit card 4321" or "Debit Card/Credit Card 4321"
// names either kind of card.
private val DEBIT_OR_BEFORE = Regex("""debit(\s+card)?\s*(/|&|or\b|and\b)\s*$""", RegexOption.IGNORE_CASE)

/**
 * A refund/reversal is INCOME, so its type alone would make a credit-card refund
 * a debit card. Look for "credit card" with this card's number within 40
 * characters: any occurrence counts, since a merchant named "CREDIT CARD
 * SERVICES" may precede the real "credit card#4321", and that merchant alone on
 * a debit charge must not flip the type. Another "card" label between the phrase
 * and the number ("CREDIT CARD SERVICES on your debit card#4321") means the
 * number belongs to that label, not to this phrase.
 */
internal fun namesCreditCard(body: String, last4: String): Boolean {
    // Banque Saudi Fransi: "By: *4321;\nCredit Card Amount: …" and "Card type: … Credit Card\nCard Number: 400000_4321".
    val number = Regex.escape(last4)
    if (Regex("""\*$number;\s*credit card\b|\bcard type\s*:[^\n]*\bcredit card\s*\n\s*card number\s*:\s*\d+_$number\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(body)
    ) return true
    var idx = body.indexOf("credit card", ignoreCase = true)
    while (idx >= 0) {
        val at = body.indexOf(last4, idx)
        if (at in idx..idx + 40 &&
            !body.substring(minOf(idx + "credit card".length, at), at).contains("card", ignoreCase = true) &&
            !DEBIT_OR_BEFORE.containsMatchIn(body.substring(maxOf(0, idx - 20), idx))
        ) return true
        idx = body.indexOf("credit card", idx + 1, ignoreCase = true)
    }
    return false
}
