package com.pennywiseai.shared.data.repository

import com.pennywiseai.shared.data.local.dao.SharedLedgerDao
import com.pennywiseai.shared.data.local.dao.SharedTransactionDao
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.repository.mapper.toDomain
import com.pennywiseai.shared.data.repository.mapper.toEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RoomSharedTransactionRepository(
    private val dao: SharedTransactionDao,
    private val ledger: SharedLedgerDao
) : SharedTransactionRepository {
    override fun observeTransactions(): Flow<List<SharedTransaction>> =
        dao.observeTransactions().map { list -> list.map { it.toDomain() } }

    override suspend fun getById(id: Long): SharedTransaction? =
        dao.getWithSplitsById(id)?.toDomain()

    override suspend fun getByHash(hash: String): SharedTransaction? =
        dao.getByHash(hash)?.toDomain()

    override suspend fun getByReference(reference: String): SharedTransaction? =
        dao.getByReference(reference)?.toDomain()

    override suspend fun getByAmountAndDate(
        amountMinor: Long,
        currency: String,
        startEpochMillis: Long,
        endEpochMillis: Long
    ): List<SharedTransaction> = dao.getByAmountAndDate(amountMinor, currency, startEpochMillis, endEpochMillis).map { it.toDomain() }

    override suspend fun insert(
        transaction: SharedTransaction,
        opensAccount: Boolean,
        resolvesUnrecognizedSmsId: Long?,
        sourceSmsBody: String?
    ): Long = ledger.insert(transaction.toEntity(), opensAccount, currentTimeMillis(), resolvesUnrecognizedSmsId, sourceSmsBody)

    override suspend fun insertAll(transactions: List<SharedTransaction>) {
        ledger.insertAll(transactions.map { it.toEntity() }, currentTimeMillis())
    }

    override suspend fun update(transaction: SharedTransaction, opensAccount: Boolean) {
        ledger.update(transaction.toEntity(), opensAccount, currentTimeMillis())
    }

    override suspend fun softDelete(id: Long, updatedAtEpochMillis: Long) {
        ledger.softDelete(id, updatedAtEpochMillis)
    }

    override suspend fun insertTransfer(from: SharedTransaction, to: SharedTransaction): Boolean =
        ledger.insertTransfer(from.toEntity(), to.toEntity(), currentTimeMillis())

    override suspend fun updateTransfer(from: SharedTransaction, to: SharedTransaction) {
        ledger.updateTransfer(from.toEntity(), to.toEntity(), currentTimeMillis())
    }

    override suspend fun getTransferLegs(pairId: String): List<SharedTransaction> =
        dao.getLiveTransferLegs(pairId).map { it.toDomain() }

    override suspend fun replaceSplits(id: Long, splits: List<SharedTransactionSplit>) {
        ledger.replaceSplits(id, splits, currentTimeMillis())
    }

    override suspend fun setCounting(id: Long, isRefund: Boolean, excludedFromAnalytics: Boolean, updatedAtEpochMillis: Long): Boolean =
        dao.setCounting(id, isRefund, excludedFromAnalytics, updatedAtEpochMillis) > 0
}
