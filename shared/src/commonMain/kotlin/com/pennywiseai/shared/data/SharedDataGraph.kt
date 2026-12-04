package com.pennywiseai.shared.data

import com.pennywiseai.shared.data.bootstrap.SharedDataInitializer
import com.pennywiseai.shared.data.local.SharedDatabase
import com.pennywiseai.shared.data.local.SharedDatabaseFactory
import com.pennywiseai.shared.data.repository.RoomSharedAccountRepository
import com.pennywiseai.shared.data.repository.RoomSharedBudgetRepository
import com.pennywiseai.shared.data.repository.RoomSharedCategoryRepository
import com.pennywiseai.shared.data.repository.RoomSharedExchangeRateRepository
import com.pennywiseai.shared.data.repository.RoomSharedMerchantMappingRepository
import com.pennywiseai.shared.data.repository.RoomSharedRuleRepository
import com.pennywiseai.shared.data.repository.RoomSharedSubscriptionRepository
import com.pennywiseai.shared.data.repository.RoomSharedTransactionRepository
import com.pennywiseai.shared.data.repository.SharedAccountRepository
import com.pennywiseai.shared.data.repository.SharedBudgetRepository
import com.pennywiseai.shared.data.repository.SharedCategoryRepository
import com.pennywiseai.shared.data.repository.SharedExchangeRateRepository
import com.pennywiseai.shared.data.repository.SharedMerchantMappingRepository
import com.pennywiseai.shared.data.repository.SharedRuleRepository
import com.pennywiseai.shared.data.repository.SharedSubscriptionRepository
import com.pennywiseai.shared.data.repository.SharedTransactionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SharedDataGraph private constructor(
    val database: SharedDatabase,
    val transactionRepository: SharedTransactionRepository,
    val categoryRepository: SharedCategoryRepository,
    val subscriptionRepository: SharedSubscriptionRepository,
    val accountRepository: SharedAccountRepository,
    val merchantMappingRepository: SharedMerchantMappingRepository,
    val ruleRepository: SharedRuleRepository,
    val exchangeRateRepository: SharedExchangeRateRepository,
    val budgetRepository: SharedBudgetRepository
) {
    private val initializer = SharedDataInitializer(categoryRepository)

    suspend fun initialize() {
        initializer.seedDefaultCategoriesIfNeeded()
    }

    companion object {
        internal const val DEFAULT_PROFILE_ID = "personal"
        private val profilePattern = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val selectedProfile = MutableStateFlow(SharedProfileSelection(DEFAULT_PROFILE_ID))
        private val scopes = MutableStateFlow<Map<String, SharedLedgerScope>>(emptyMap())

        /** Captures the current graph. Keep the returned instance for the lifetime of an operation. */
        fun getInstance(): SharedDataGraph = forProfile(activeProfileId())

        internal fun activeProfileId(): String = currentSelection().profileId

        internal fun currentSelection(): SharedProfileSelection = selectedProfile.value

        internal fun normalizeProfileId(profileId: String): String = profileId.lowercase().also {
            require(it == DEFAULT_PROFILE_ID || profilePattern.matches(it)) { "Invalid ledger profile." }
        }

        internal fun selectProfile(profileId: String) {
            val key = normalizeProfileId(profileId)
            selectedProfile.update { current ->
                if (current.profileId == key) current else SharedProfileSelection(key)
            }
        }

        internal fun forProfile(profileId: String): SharedDataGraph = scope(profileId).graph()

        internal fun scope(profileId: String): SharedLedgerScope {
            val key = normalizeProfileId(profileId)
            val candidate = SharedLedgerScope(key)
            while (true) {
                val current = scopes.value
                current[key]?.let { return it }
                if (scopes.compareAndSet(current, current + (key to candidate))) return candidate
            }
        }

        internal fun reopen(expected: SharedLedgerScope) {
            val replacement = SharedLedgerScope(expected.profileId)
            while (true) {
                val current = scopes.value
                check(current[expected.profileId] === expected && !expected.available) { "There is no pending reset." }
                if (scopes.compareAndSet(current, current + (expected.profileId to replacement))) return
            }
        }

        internal fun isCurrent(scope: SharedLedgerScope): Boolean = scopes.value[scope.profileId] === scope

        fun create(factory: SharedDatabaseFactory = SharedDatabaseFactory()): SharedDataGraph {
            return create(factory.createDatabase())
        }

        internal fun create(database: SharedDatabase): SharedDataGraph {
            return SharedDataGraph(
                database = database,
                transactionRepository = RoomSharedTransactionRepository(database.transactionDao(), database.ledgerDao()),
                categoryRepository = RoomSharedCategoryRepository(database.categoryDao()),
                subscriptionRepository = RoomSharedSubscriptionRepository(database.subscriptionDao()),
                accountRepository = RoomSharedAccountRepository(database.accountBalanceDao(), database.cardDao(), database.transactionDao()),
                merchantMappingRepository = RoomSharedMerchantMappingRepository(database.merchantMappingDao()),
                ruleRepository = RoomSharedRuleRepository(database.ruleDao()),
                exchangeRateRepository = RoomSharedExchangeRateRepository(database.exchangeRateDao()),
                budgetRepository = RoomSharedBudgetRepository(database.budgetDao())
            )
        }
    }
}

/** Identity changes when the user switches ledgers, even if they later switch back. */
internal class SharedProfileSelection(val profileId: String)

/** A captured scope remains fenced permanently when its ledger is erased. */
internal class SharedLedgerScope(val profileId: String) {
    private val databaseGraph by lazy { SharedDataGraph.create(SharedDatabaseFactory().createDatabase(profileId)) }
    private val open = MutableStateFlow(true)
    private val resetLock = Mutex()
    private var connectionClosed = false
    private var cleared = false
    val available: Boolean get() = open.value

    fun graph(): SharedDataGraph {
        check(available) { "This ledger is temporarily unavailable." }
        val graph = databaseGraph
        check(available) { "This ledger is temporarily unavailable." }
        return graph
    }

    fun fence() { open.value = false }

    suspend fun clear() = resetLock.withLock {
        check(SharedDataGraph.isCurrent(this)) { "This ledger session has ended." }
        fence()
        // Shut down all writers that held this scope. A distinct maintenance
        // connection then clears the tables after those writes finish.
        if (!connectionClosed) {
            databaseGraph.database.close()
            connectionClosed = true
        }
        val maintenance = SharedDatabaseFactory().createDatabase(profileId)
        try {
            maintenance.clearAllTables()
            cleared = true
        } finally {
            maintenance.close()
        }
    }

    suspend fun reopen() = resetLock.withLock {
        check(cleared) { "The ledger has not been cleared." }
        SharedDataGraph.reopen(this)
    }
}
