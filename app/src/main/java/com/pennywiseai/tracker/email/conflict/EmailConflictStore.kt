package com.pennywiseai.tracker.email.conflict

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.manager.EmailChannelTag
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

private val Context.emailConflictDataStore: DataStore<Preferences> by preferencesDataStore(name = "email_conflicts")

@Serializable
data class ConflictSideSnapshot(
    val channelLabel: String,
    val amount: String,
    val currency: String,
    val transactionType: String,
    val merchant: String,
    val bankName: String?,
    val accountLast4: String?,
    val reference: String?,
    val dateTimeMillis: Long,
    val rawSnippet: String
)

@Serializable
data class HeldParsedTransactionPayload(
    val amount: String,
    val typeName: String,
    val merchant: String?,
    val reference: String?,
    val accountLast4: String?,
    val balance: String? = null,
    val creditLimit: String? = null,
    val smsBody: String,
    val sender: String,
    val timestamp: Long,
    val bankName: String,
    val transactionHash: String? = null,
    val isFromCard: Boolean = false,
    val currency: String = "INR",
    val fromAccount: String? = null,
    val toAccount: String? = null,
    val isMobileWallet: Boolean = false,
    val accountCurrency: String? = null
) {
    fun toParsedTransaction(): ParsedTransaction = ParsedTransaction(
        amount = BigDecimal(amount),
        type = TransactionType.valueOf(typeName),
        merchant = merchant,
        reference = reference,
        accountLast4 = accountLast4,
        balance = balance?.let { BigDecimal(it) },
        creditLimit = creditLimit?.let { BigDecimal(it) },
        smsBody = smsBody,
        sender = sender,
        timestamp = timestamp,
        bankName = bankName,
        transactionHash = transactionHash,
        isFromCard = isFromCard,
        currency = currency,
        fromAccount = fromAccount,
        toAccount = toAccount,
        isMobileWallet = isMobileWallet,
        accountCurrency = accountCurrency
    )

    companion object {
        fun fromParsedTransaction(tx: ParsedTransaction): HeldParsedTransactionPayload =
            HeldParsedTransactionPayload(
                amount = tx.amount.toPlainString(),
                typeName = tx.type.name,
                merchant = tx.merchant,
                reference = tx.reference,
                accountLast4 = tx.accountLast4,
                balance = tx.balance?.toPlainString(),
                creditLimit = tx.creditLimit?.toPlainString(),
                smsBody = tx.smsBody,
                sender = tx.sender,
                timestamp = tx.timestamp,
                bankName = tx.bankName,
                transactionHash = tx.transactionHash,
                isFromCard = tx.isFromCard,
                currency = tx.currency,
                fromAccount = tx.fromAccount,
                toAccount = tx.toAccount,
                isMobileWallet = tx.isMobileWallet,
                accountCurrency = tx.accountCurrency
            )
    }
}

@Serializable
data class PendingTransactionConflict(
    val id: String,
    val existingTransactionId: Long,
    val incomingIsEmail: Boolean,
    val conflictReason: String,
    val createdAtMillis: Long,
    val existingSnapshot: ConflictSideSnapshot,
    val incomingSnapshot: ConflictSideSnapshot,
    val incomingPayload: HeldParsedTransactionPayload
)

/**
 * Unbacked-up DataStore queue of unresolved SMS <-> Email transaction conflicts.
 */
@Singleton
class EmailConflictStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val json = Json { ignoreUnknownKeys = true }

    val pendingConflicts: Flow<List<PendingTransactionConflict>> =
        context.emailConflictDataStore.data.map { prefs ->
            decodeList(prefs[KEY_CONFLICTS])
        }

    suspend fun getAll(): List<PendingTransactionConflict> = pendingConflicts.first()

    suspend fun getById(id: String): PendingTransactionConflict? =
        getAll().firstOrNull { it.id == id }

    /**
     * Adds a conflict if the same `(existingTransactionId, incomingHash/key)` pair is not already queued.
     * Returns the updated pending conflict list size.
     */
    suspend fun addConflict(
        existing: TransactionEntity,
        incomingParsed: ParsedTransaction,
        incomingIsEmail: Boolean,
        conflictReason: String
    ): Int {
        val incomingHash = incomingParsed.transactionHash?.takeIf { it.isNotBlank() }
            ?: incomingParsed.generateTransactionId()
        val deterministicId = "${existing.id}:$incomingHash"

        val existingIsEmail = EmailChannelTag.isEmailSender(existing.smsSender)
        val existingMillis = existing.dateTime
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        val newConflict = PendingTransactionConflict(
            id = deterministicId,
            existingTransactionId = existing.id,
            incomingIsEmail = incomingIsEmail,
            conflictReason = conflictReason,
            createdAtMillis = System.currentTimeMillis(),
            existingSnapshot = ConflictSideSnapshot(
                channelLabel = if (existingIsEmail) "Email" else "SMS",
                amount = existing.amount.toPlainString(),
                currency = existing.currency,
                transactionType = existing.transactionType.name,
                merchant = existing.merchantName,
                bankName = existing.bankName,
                accountLast4 = existing.accountNumber,
                reference = existing.reference,
                dateTimeMillis = existingMillis,
                rawSnippet = existing.smsBody.orEmpty().take(300)
            ),
            incomingSnapshot = ConflictSideSnapshot(
                channelLabel = if (incomingIsEmail) "Email" else "SMS",
                amount = incomingParsed.amount.toPlainString(),
                currency = incomingParsed.currency,
                transactionType = incomingParsed.type.name,
                merchant = incomingParsed.merchant ?: "Unknown Merchant",
                bankName = incomingParsed.bankName,
                accountLast4 = incomingParsed.accountLast4,
                reference = incomingParsed.reference,
                dateTimeMillis = incomingParsed.timestamp,
                rawSnippet = incomingParsed.smsBody.take(300)
            ),
            incomingPayload = HeldParsedTransactionPayload.fromParsedTransaction(incomingParsed)
        )

        var newCount = 0
        context.emailConflictDataStore.edit { prefs ->
            val current = decodeList(prefs[KEY_CONFLICTS]).toMutableList()
            if (current.none { it.id == deterministicId }) {
                current += newConflict
            }
            newCount = current.size
            prefs[KEY_CONFLICTS] = json.encodeToString(current)
        }
        return newCount
    }

    suspend fun removeConflict(id: String): Int {
        var remaining = 0
        context.emailConflictDataStore.edit { prefs ->
            val updated = decodeList(prefs[KEY_CONFLICTS]).filterNot { it.id == id }
            remaining = updated.size
            prefs[KEY_CONFLICTS] = json.encodeToString(updated)
        }
        return remaining
    }

    suspend fun clearAll() {
        context.emailConflictDataStore.edit { prefs ->
            prefs.remove(KEY_CONFLICTS)
        }
    }

    private fun decodeList(raw: String?): List<PendingTransactionConflict> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<PendingTransactionConflict>>(raw)
        }.getOrDefault(emptyList())
    }

    private companion object {
        val KEY_CONFLICTS = stringPreferencesKey("pending_conflicts_json")
    }
}
