package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.CardDao
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.demo.DemoDataStore
import com.pennywiseai.tracker.data.demo.DemoModeManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import java.math.BigDecimal
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class CardRepository @Inject constructor(
    private val cardDao: CardDao,
    private val demoModeManager: DemoModeManager? = null,
    private val demoDataStore: DemoDataStore? = null
) {
    /** Compatibility constructor for unit tests. */
    constructor(cardDao: CardDao) : this(cardDao, null, null)

    private fun <T> withDemoBranch(
        demoFlow: () -> Flow<T>,
        realFlow: () -> Flow<T>
    ): Flow<T> {
        val dmm = demoModeManager ?: return realFlow()
        return dmm.isDemoModeActive.flatMapLatest { isDemo ->
            if (isDemo && demoDataStore != null) demoFlow() else realFlow()
        }
    }
    
    suspend fun insertCard(card: CardEntity): Long {
        return cardDao.insertCard(card)
    }
    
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
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.cards.value.firstOrNull {
                it.bankName.equals(bankName, ignoreCase = true) && it.cardLast4 == cardLast4
            }
        }
        return cardDao.getCard(bankName, cardLast4)
    }
    
    suspend fun getCardById(cardId: Long): CardEntity? {
        return cardDao.getCardById(cardId)
    }
    
    suspend fun findCard(cardLast4: String): CardEntity? {
        // Return first matching card (in case of multiple banks with same last4)
        val cards = cardDao.getCardsByLast4(cardLast4)
        return cards.firstOrNull()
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
    
    suspend fun getCardsForAccount(accountLast4: String): List<CardEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.cards.value.filter { it.accountLast4 == accountLast4 }
        }
        return cardDao.getCardsForAccount(accountLast4)
    }
    
    fun getCardsForAccountFlow(accountLast4: String): Flow<List<CardEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.cards.map { list -> list.filter { it.accountLast4 == accountLast4 } } },
        realFlow = { cardDao.getCardsForAccountFlow(accountLast4) }
    )
    
    suspend fun getOrphanedDebitCards(): List<CardEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.cards.value.filter { it.cardType == CardType.DEBIT && it.accountLast4 == null }
        }
        return cardDao.getOrphanedCards(CardType.DEBIT)
    }
    
    suspend fun getOrphanedCreditCards(): List<CardEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.cards.value.filter { it.cardType == CardType.CREDIT }
        }
        return cardDao.getOrphanedCards(CardType.CREDIT)
    }
    
    fun getAllActiveCards(): Flow<List<CardEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.cards.map { list -> list.filter { it.isActive } } },
        realFlow = { cardDao.getAllActiveCards() }
    )
    
    fun getAllCards(): Flow<List<CardEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.cards },
        realFlow = { cardDao.getAllCards() }
    )
    
    suspend fun linkCardToAccount(cardId: Long, accountLast4: String?) {
        cardDao.linkCardToAccount(cardId, accountLast4)
    }
    
    suspend fun unlinkCard(cardId: Long) {
        cardDao.linkCardToAccount(cardId, null)
    }
    
    suspend fun setCardActive(cardId: Long, isActive: Boolean) {
        cardDao.setCardActive(cardId, isActive)
    }
    
    suspend fun getCardCount(): Int {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.cards.value.size
        }
        return cardDao.getCardCount()
    }
    
    suspend fun getCardCountByType(cardType: CardType): Int {
        return cardDao.getCardCountByType(cardType)
    }
    
    suspend fun getBankCards(bankName: String, cardType: CardType): List<CardEntity> {
        return cardDao.getBankCards(bankName, cardType)
    }
    
    /**
     * Determines the target account for a transaction based on card type.
     * For debit cards, returns the linked account.
     * For credit cards or orphaned cards, returns the card's own number.
     */
    suspend fun getTargetAccount(cardLast4: String, bankName: String): String {
        val card = getCard(bankName, cardLast4)
        
        return when {
            card == null -> cardLast4 // Unknown card, use as-is
            card.cardType == CardType.DEBIT && card.accountLast4 != null -> card.accountLast4
            else -> cardLast4 // Credit card or orphaned debit card
        }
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
