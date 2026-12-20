package com.pennywiseai.tracker.data.demo

import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetCategoryEntity
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.FreezePeriodEntity
import com.pennywiseai.tracker.data.database.entity.GoalContributionEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanEntity
import com.pennywiseai.tracker.data.database.entity.LoanShareEntity
import com.pennywiseai.tracker.data.database.entity.LoanStatus
import com.pennywiseai.tracker.data.database.entity.RecurringFrequency
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLinkEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLocationEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.manager.EmailChannelTag
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.data.repository.TransactionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DemoDataStore @Inject constructor() {

    private val _transactions = MutableStateFlow<List<TransactionEntity>>(emptyList())
    val transactions: StateFlow<List<TransactionEntity>> = _transactions.asStateFlow()

    private val _splits = MutableStateFlow<Map<Long, List<TransactionSplitEntity>>>(emptyMap())
    val splits: StateFlow<Map<Long, List<TransactionSplitEntity>>> = _splits.asStateFlow()

    private val _links = MutableStateFlow<List<TransactionLinkEntity>>(emptyList())
    val links: StateFlow<List<TransactionLinkEntity>> = _links.asStateFlow()

    private val _accounts = MutableStateFlow<List<AccountBalanceEntity>>(emptyList())
    val accounts: StateFlow<List<AccountBalanceEntity>> = _accounts.asStateFlow()

    private val _subscriptions = MutableStateFlow<List<SubscriptionEntity>>(emptyList())
    val subscriptions: StateFlow<List<SubscriptionEntity>> = _subscriptions.asStateFlow()

    private val _tags = MutableStateFlow<Map<Long, List<String>>>(emptyMap())
    val tags: StateFlow<Map<Long, List<String>>> = _tags.asStateFlow()

    private val _locations = MutableStateFlow<Map<Long, TransactionLocationEntity>>(emptyMap())
    val locations: StateFlow<Map<Long, TransactionLocationEntity>> = _locations.asStateFlow()

    private val _groups = MutableStateFlow<List<TransactionGroupEntity>>(emptyList())
    val groups: StateFlow<List<TransactionGroupEntity>> = _groups.asStateFlow()

    private val _loans = MutableStateFlow<List<LoanEntity>>(emptyList())
    val loans: StateFlow<List<LoanEntity>> = _loans.asStateFlow()

    private val _loanShares = MutableStateFlow<List<LoanShareEntity>>(emptyList())
    val loanShares: StateFlow<List<LoanShareEntity>> = _loanShares.asStateFlow()

    private val _goals = MutableStateFlow<List<GoalEntity>>(emptyList())
    val goals: StateFlow<List<GoalEntity>> = _goals.asStateFlow()

    private val _goalContributions = MutableStateFlow<List<GoalContributionEntity>>(emptyList())
    val goalContributions: StateFlow<List<GoalContributionEntity>> = _goalContributions.asStateFlow()

    private val _budgets = MutableStateFlow<List<BudgetEntity>>(emptyList())
    val budgets: StateFlow<List<BudgetEntity>> = _budgets.asStateFlow()

    private val _budgetCategories = MutableStateFlow<List<BudgetCategoryEntity>>(emptyList())
    val budgetCategories: StateFlow<List<BudgetCategoryEntity>> = _budgetCategories.asStateFlow()

    private val _cards = MutableStateFlow<List<CardEntity>>(emptyList())
    val cards: StateFlow<List<CardEntity>> = _cards.asStateFlow()

    private val _recurringTransactions = MutableStateFlow<List<RecurringTransactionEntity>>(emptyList())
    val recurringTransactions: StateFlow<List<RecurringTransactionEntity>> = _recurringTransactions.asStateFlow()

    private val _freezePeriods = MutableStateFlow<List<FreezePeriodEntity>>(emptyList())
    val freezePeriods: StateFlow<List<FreezePeriodEntity>> = _freezePeriods.asStateFlow()

    fun addFreezePeriod(period: FreezePeriodEntity): Long {
        val nextId = (_freezePeriods.value.maxOfOrNull { it.id } ?: 8000L) + 1
        _freezePeriods.value = listOf(period.copy(id = nextId)) + _freezePeriods.value
        return nextId
    }

    fun updateFreezePeriod(period: FreezePeriodEntity) {
        _freezePeriods.value = _freezePeriods.value.map {
            if (it.id == period.id) period else it
        }
    }

    fun deleteFreezePeriod(id: Long) {
        _freezePeriods.value = _freezePeriods.value.filterNot { it.id == id }
    }

    fun isTimestampFrozen(dateTime: LocalDateTime): Boolean =
        _freezePeriods.value.any { it.isEnabled && !dateTime.isBefore(it.startDateTime) && !dateTime.isAfter(it.endDateTime) }

    fun isTransactionFrozen(tx: TransactionEntity): Boolean =
        tx.isFrozen || isTimestampFrozen(tx.dateTime)

    fun setLocation(transactionId: Long, latitude: Double, longitude: Double, accuracy: Float? = null) {
        val entity = TransactionLocationEntity(
            id = 8000L + transactionId,
            transactionId = transactionId,
            latitude = latitude,
            longitude = longitude,
            accuracy = accuracy,
            createdAt = LocalDateTime.now()
        )
        _locations.value = _locations.value + (transactionId to entity)
    }

    fun removeLocation(transactionId: Long) {
        _locations.value = _locations.value - transactionId
    }

    private val _demoChatMessages = MutableStateFlow<List<com.pennywiseai.tracker.data.database.entity.ChatMessage>>(emptyList())
    val demoChatMessages: StateFlow<List<com.pennywiseai.tracker.data.database.entity.ChatMessage>> = _demoChatMessages.asStateFlow()

    fun addDemoChatMessage(message: com.pennywiseai.tracker.data.database.entity.ChatMessage) {
        _demoChatMessages.value = _demoChatMessages.value + message
    }

    fun clearDemoChatMessages() {
        _demoChatMessages.value = emptyList()
    }

    private var currentCurrency: String = "USD"

    init {
        initDemoData("USD")
    }

    fun initDemoData(currency: String) {
        clearDemoChatMessages()
        currentCurrency = currency
        val now = LocalDateTime.now()

        // ── 1. Demo Accounts ──
        val demoAccounts = listOf(
            AccountBalanceEntity(
                id = 8001L,
                bankName = "Chase Total Checking",
                accountLast4 = "4321",
                balance = BigDecimal("4250.75"),
                timestamp = now,
                currency = currency,
                accountType = "CURRENT"
            ),
            AccountBalanceEntity(
                id = 8002L,
                bankName = "Ally High-Yield Savings",
                accountLast4 = "8899",
                balance = BigDecimal("18500.00"),
                timestamp = now,
                currency = currency,
                accountType = "SAVINGS"
            ),
            AccountBalanceEntity(
                id = 8003L,
                bankName = "Amex Gold Card",
                accountLast4 = "1004",
                balance = BigDecimal("-384.50"),
                creditLimit = BigDecimal("10000.00"),
                isCreditCard = true,
                timestamp = now,
                currency = currency,
                accountType = "CREDIT"
            ),
            AccountBalanceEntity(
                id = 8004L,
                bankName = "Vanguard S&P 500 Index",
                accountLast4 = "5522",
                balance = BigDecimal("32450.00"),
                timestamp = now,
                currency = currency,
                accountType = "INVESTMENT"
            ),
            AccountBalanceEntity(
                id = 8005L,
                bankName = "Cash / Wallet",
                accountLast4 = "CASH",
                balance = BigDecimal("140.00"),
                timestamp = now,
                currency = currency,
                accountType = "CASH"
            )
        )

        // ── 2. Demo Transactions ──
        val demoTransactions = listOf(
            TransactionEntity(
                id = 9001L,
                amount = BigDecimal("18.50"),
                merchantName = "Sweetgreen",
                category = "Food & Dining",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusHours(2),
                description = "Warm bowl lunch",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                smsSender = "VM-CHASEB-S",
                smsBody = "Spent $currency 18.50 on Chase Card xx4321 at Sweetgreen today.",
                currency = currency,
                transactionHash = "demo_hash_9001"
            ),
            TransactionEntity(
                id = 9002L,
                amount = BigDecimal("142.80"),
                merchantName = "Target Superstore",
                category = "Groceries",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(1).withHour(15).withMinute(30),
                description = "Weekly household run & pantry restocking",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                groupId = 4002L,
                currency = currency,
                transactionHash = "demo_hash_9002"
            ),
            TransactionEntity(
                id = 9003L,
                amount = BigDecimal("45.00"),
                merchantName = "Shell Oil",
                category = "Travel",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(2).withHour(11).withMinute(15),
                description = "Fuel fill-up",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                smsSender = "VM-CHASEB-S",
                smsBody = "Debited $currency 45.00 from Chase A/c xx4321 at Shell Oil.",
                currency = currency,
                transactionHash = "demo_hash_9003"
            ),
            TransactionEntity(
                id = 9004L,
                amount = BigDecimal("95.20"),
                merchantName = "ConEdison Electric",
                category = "Bills & Utilities",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(3).withHour(9).withMinute(0),
                description = "Monthly electricity & utilities",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                groupId = 4002L,
                currency = currency,
                transactionHash = "demo_hash_9004"
            ),
            TransactionEntity(
                id = 9005L,
                amount = BigDecimal("34.00"),
                merchantName = "AMC Theatres",
                category = "Entertainment",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(4).withHour(20).withMinute(15),
                description = "Weekend movie night",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                currency = currency,
                transactionHash = "demo_hash_9005"
            ),
            TransactionEntity(
                id = 9006L,
                amount = BigDecimal("135.00"),
                merchantName = "Bistro Client Dinner",
                category = "Food & Dining",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(5).withHour(19).withMinute(30),
                description = "Annual strategy planning dinner with client partners",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                groupId = 4001L,
                profileId = 2L,
                currency = currency,
                transactionHash = "demo_hash_9006"
            ),
            TransactionEntity(
                id = 9007L,
                amount = BigDecimal("135.00"),
                merchantName = "Client Dinner Reimbursement",
                category = "Reimbursement",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(3).withHour(14).withMinute(10),
                description = "Expense claim #4092 approved and reimbursed by client",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                profileId = 2L,
                currency = currency,
                transactionHash = "demo_hash_9007"
            ),
            TransactionEntity(
                id = 9008L,
                amount = BigDecimal("4800.00"),
                merchantName = "Tech Corp Payroll",
                category = "Salary",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(6).withHour(8).withMinute(0),
                description = "Monthly salary direct deposit",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9008"
            ),
            TransactionEntity(
                id = 9009L,
                amount = BigDecimal("750.00"),
                merchantName = "Freelance Consulting",
                category = "Income",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(8).withHour(16).withMinute(45),
                description = "Quarterly UX design retainer payment",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                profileId = 2L,
                currency = currency,
                transactionHash = "demo_hash_9009"
            ),
            TransactionEntity(
                id = 9010L,
                amount = BigDecimal("500.00"),
                merchantName = "Transfer to Savings",
                category = "Others",
                transactionType = TransactionType.TRANSFER,
                dateTime = now.minusDays(7).withHour(10).withMinute(0),
                description = "Monthly automated emergency fund savings transfer",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                fromBankName = "Chase Total Checking",
                fromAccount = "4321",
                toBankName = "Ally High-Yield Savings",
                toAccount = "8899",
                transferPairId = "demo_transfer_pair_1",
                currency = currency,
                transactionHash = "demo_hash_9010"
            ),
            TransactionEntity(
                id = 9011L,
                amount = BigDecimal("384.50"),
                merchantName = "Amex Statement Payment",
                category = "Bills & Utilities",
                transactionType = TransactionType.CREDIT,
                dateTime = now.minusDays(9).withHour(12).withMinute(0),
                description = "Amex Gold Card autopay settlement",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                fromBankName = "Chase Total Checking",
                fromAccount = "4321",
                toBankName = "Amex Gold Card",
                toAccount = "1004",
                currency = currency,
                transactionHash = "demo_hash_9011"
            ),
            TransactionEntity(
                id = 9012L,
                amount = BigDecimal("600.00"),
                merchantName = "Vanguard S&P 500 Index SIP",
                category = "Investments",
                transactionType = TransactionType.INVESTMENT,
                dateTime = now.minusDays(10).withHour(9).withMinute(30),
                description = "Monthly broad-market index fund automated contribution",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                fromBankName = "Chase Total Checking",
                fromAccount = "4321",
                toBankName = "Vanguard S&P 500 Index",
                toAccount = "5522",
                currency = currency,
                transactionHash = "demo_hash_9012"
            ),
            TransactionEntity(
                id = 9013L,
                amount = BigDecimal("500.00"),
                merchantName = "Security Deposit Escrow",
                category = "Income",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(12).withHour(14).withMinute(20),
                description = "Apartment lease security deposit return (pass-through)",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                excludedFromAnalytics = true,
                currency = currency,
                transactionHash = "demo_hash_9013"
            ),
            TransactionEntity(
                id = 9014L,
                amount = BigDecimal("22.99"),
                merchantName = "Netflix 4K Premium",
                category = "Entertainment",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(14).withHour(3).withMinute(0),
                description = "Monthly streaming subscription",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                isRecurring = true,
                currency = currency,
                transactionHash = "demo_hash_9014"
            ),
            TransactionEntity(
                id = 9015L,
                amount = BigDecimal("16.99"),
                merchantName = "Spotify Family",
                category = "Entertainment",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(18).withHour(4).withMinute(0),
                description = "Monthly music streaming family plan",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                isRecurring = true,
                currency = currency,
                transactionHash = "demo_hash_9015"
            ),
            TransactionEntity(
                id = 9016L,
                amount = BigDecimal("350.00"),
                merchantName = "Grand Hyatt Conference & Stay",
                category = "Travel",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(4).withHour(18).withMinute(0),
                description = "Tech Summit hotel booking and team working dinner",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                groupId = 4001L,
                profileId = 2L,
                currency = currency,
                transactionHash = "demo_hash_9016"
            ),
            TransactionEntity(
                id = 9017L,
                amount = BigDecimal("150.00"),
                merchantName = "Hyatt Partial Room Refund",
                category = "Refund",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(2).withHour(16).withMinute(30),
                description = "Early checkout refund credit for night 3",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9017"
            ),
            TransactionEntity(
                id = 9018L,
                amount = BigDecimal("100.00"),
                merchantName = "Alex Dinner Share Reimbursement",
                category = "Reimbursement",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(1).withHour(12).withMinute(15),
                description = "Settlement from Alex for team dinner split",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9018"
            ),
            TransactionEntity(
                id = 9019L,
                amount = BigDecimal("45.80"),
                merchantName = "Ally Savings Interest",
                category = "Interest",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(15).withHour(23).withMinute(59),
                description = "Monthly accrued savings interest payment",
                bankName = "Ally High-Yield Savings",
                accountNumber = "8899",
                currency = currency,
                transactionHash = "demo_hash_9019"
            ),
            TransactionEntity(
                id = 9020L,
                amount = BigDecimal("65.25"),
                merchantName = "Amex Reward CashBack",
                category = "Rewards",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(11).withHour(10).withMinute(0),
                description = "Quarterly statement cashback reward redemption",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                currency = currency,
                transactionHash = "demo_hash_9020"
            ),
            TransactionEntity(
                id = 9021L,
                amount = BigDecimal("200.00"),
                merchantName = "Roommate Security Deposit Refund",
                category = "Refund",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(13).withHour(15).withMinute(45),
                description = "Pass-through utility deposit refund - excluded from analytics",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                excludedFromAnalytics = true,
                transactionHash = "demo_hash_9021"
            ),
            // ── Linked Duplicates (1-duplicate direct cluster on #9001; 2-duplicate cluster on #9003) ──
            TransactionEntity(
                id = 9022L,
                amount = BigDecimal("18.50"),
                merchantName = "Sweetgreen Salads",
                category = "Food & Dining",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusHours(2).minusMinutes(2),
                description = "Email confirmation linked as duplicate of #9001",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                smsSender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in"),
                smsBody = "Dear Customer, $currency 18.50 was spent at Sweetgreen on your card ending 4321.",
                duplicateOfId = 9001L,
                excludedFromAnalytics = true,
                currency = currency,
                transactionHash = "email:demo_hash_9022"
            ),
            TransactionEntity(
                id = 9023L,
                amount = BigDecimal("45.00"),
                merchantName = "Shell Station",
                category = "Travel",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(2).withHour(11).withMinute(13),
                description = "Email receipt linked as duplicate of #9003",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                smsSender = EmailChannelTag.encodeSender("alerts@chase.com"),
                smsBody = "Alert: A charge of $currency 45.00 at Shell Station was posted to your account ending 4321.",
                duplicateOfId = 9003L,
                excludedFromAnalytics = true,
                currency = currency,
                transactionHash = "email:demo_hash_9023"
            ),
            TransactionEntity(
                id = 9024L,
                amount = BigDecimal("45.00"),
                merchantName = "Shell Oil Pump #4",
                category = "Travel",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(2).withHour(11).withMinute(15).plusSeconds(20),
                description = "Push notification linked as duplicate of #9003",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                smsSender = "NOTIF_GPAY",
                smsBody = "Paid $currency 45.00 to Shell Oil via Google Pay",
                duplicateOfId = 9003L,
                excludedFromAnalytics = true,
                currency = currency,
                transactionHash = "notif:demo_hash_9024"
            ),
            // ── Full Coverage of Built-in Expense, Credit & Investment Categories ──
            TransactionEntity(
                id = 9025L,
                amount = BigDecimal("68.00"),
                merchantName = "City Pharmacy & Wellness",
                category = "Healthcare",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(3).withHour(17).withMinute(20),
                description = "Prescription & dental checkup",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9025"
            ),
            TransactionEntity(
                id = 9026L,
                amount = BigDecimal("42.00"),
                merchantName = "Modern Cuts Studio",
                category = "Personal Care",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(5).withHour(16).withMinute(0),
                description = "Haircut & grooming",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                currency = currency,
                transactionHash = "demo_hash_9026"
            ),
            TransactionEntity(
                id = 9027L,
                amount = BigDecimal("199.00"),
                merchantName = "Coursera Annual Specialization",
                category = "Education",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(7).withHour(11).withMinute(45),
                description = "Online ML engineering course",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                currency = currency,
                transactionHash = "demo_hash_9027"
            ),
            TransactionEntity(
                id = 9028L,
                amount = BigDecimal("54.99"),
                merchantName = "T-Mobile 5G Unlimited",
                category = "Mobile",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(8).withHour(9).withMinute(15),
                description = "Monthly mobile & data plan",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                isRecurring = true,
                currency = currency,
                transactionHash = "demo_hash_9028"
            ),
            TransactionEntity(
                id = 9029L,
                amount = BigDecimal("128.00"),
                merchantName = "Geico Auto & Renter Shield",
                category = "Insurance",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(9).withHour(10).withMinute(30),
                description = "Monthly comprehensive policy",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9029"
            ),
            TransactionEntity(
                id = 9030L,
                amount = BigDecimal("240.00"),
                merchantName = "City Tax Filing & Obligations",
                category = "Obligations",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(10).withHour(13).withMinute(15),
                description = "Quarterly municipal & income tax obligation",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9030"
            ),
            TransactionEntity(
                id = 9031L,
                amount = BigDecimal("89.00"),
                merchantName = "Apple Store Accessories",
                category = "Shopping",
                transactionType = TransactionType.CREDIT,
                dateTime = now.minusDays(6).withHour(18).withMinute(20),
                description = "USB-C hub & MagSafe cable on credit card",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                currency = currency,
                transactionHash = "demo_hash_9031"
            ),
            TransactionEntity(
                id = 9032L,
                amount = BigDecimal("25.00"),
                merchantName = "Downtown Notary Service",
                category = "Others",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(1).withHour(11).withMinute(10),
                description = "Document notarization (pending tags review)",
                bankName = "Cash / Wallet",
                accountNumber = "CASH",
                isTagReviewed = false,
                currency = currency,
                transactionHash = "demo_hash_9032"
            ),
            TransactionEntity(
                id = 9033L,
                amount = BigDecimal("250.00"),
                merchantName = "Fidelity 500 Mutual Fund",
                category = "Mutual Funds",
                transactionType = TransactionType.INVESTMENT,
                dateTime = now.minusDays(11).withHour(10).withMinute(15),
                description = "Systematic mutual fund SIP",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9033"
            ),
            TransactionEntity(
                id = 9034L,
                amount = BigDecimal("100.00"),
                merchantName = "Coinbase Bitcoin DCA",
                category = "Crypto",
                transactionType = TransactionType.INVESTMENT,
                dateTime = now.minusDays(12).withHour(16).withMinute(0),
                description = "Weekly BTC accumulation",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9034"
            ),
            TransactionEntity(
                id = 9035L,
                amount = BigDecimal("500.00"),
                merchantName = "Ally 12-Month Fixed Deposit",
                category = "Fixed Deposits",
                transactionType = TransactionType.INVESTMENT,
                dateTime = now.minusDays(13).withHour(11).withMinute(0),
                description = "Certificate of deposit lock-in",
                bankName = "Ally High-Yield Savings",
                accountNumber = "8899",
                currency = currency,
                transactionHash = "demo_hash_9035"
            ),
            TransactionEntity(
                id = 9036L,
                amount = BigDecimal("320.00"),
                merchantName = "Fidelity Brokerage Equity",
                category = "Direct Stocks",
                transactionType = TransactionType.INVESTMENT,
                dateTime = now.minusDays(14).withHour(14).withMinute(30),
                description = "Direct equity buy order",
                bankName = "Vanguard S&P 500 Index",
                accountNumber = "5522",
                currency = currency,
                transactionHash = "demo_hash_9036"
            ),
            TransactionEntity(
                id = 9037L,
                amount = BigDecimal("180.00"),
                merchantName = "Gold Bond Tranche",
                category = "Sovereign Gold Bonds",
                transactionType = TransactionType.INVESTMENT,
                dateTime = now.minusDays(15).withHour(10).withMinute(45),
                description = "Gold bond allocation",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9037"
            ),
            TransactionEntity(
                id = 9038L,
                amount = BigDecimal("220.00"),
                merchantName = "Corporate Bond ETF",
                category = "Corporate Bonds",
                transactionType = TransactionType.INVESTMENT,
                dateTime = now.minusDays(16).withHour(13).withMinute(20),
                description = "AAA corporate bond allocation",
                bankName = "Vanguard S&P 500 Index",
                accountNumber = "5522",
                currency = currency,
                transactionHash = "demo_hash_9038"
            ),
            TransactionEntity(
                id = 9039L,
                amount = BigDecimal("300.00"),
                merchantName = "Fundrise Real Estate REIT",
                category = "Real Estate",
                transactionType = TransactionType.INVESTMENT,
                dateTime = now.minusDays(17).withHour(15).withMinute(10),
                description = "Fractional real estate portfolio",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9039"
            ),
            TransactionEntity(
                id = 9040L,
                amount = BigDecimal("150.00"),
                merchantName = "Index Options Margin",
                category = "F&O",
                transactionType = TransactionType.INVESTMENT,
                dateTime = now.minusDays(18).withHour(11).withMinute(30),
                description = "Derivatives margin hedge",
                bankName = "Vanguard S&P 500 Index",
                accountNumber = "5522",
                currency = currency,
                transactionHash = "demo_hash_9040"
            ),
            TransactionEntity(
                id = 9041L,
                amount = BigDecimal("275.00"),
                merchantName = "Retirement Pension Fund",
                category = "PPF/NSC/NPS",
                transactionType = TransactionType.INVESTMENT,
                dateTime = now.minusDays(19).withHour(9).withMinute(0),
                description = "Long-term pension tax-saving contribution",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hash_9041"
            ),
            // ── Excluded Expense + Unreviewed Tag ──
            TransactionEntity(
                id = 9042L,
                amount = BigDecimal("100.00"),
                merchantName = "ATM Cash Pass-Through",
                category = "Others",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(2).withHour(14).withMinute(0),
                description = "Cash float excluded from analytics",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                excludedFromAnalytics = true,
                isTagReviewed = false,
                currency = currency,
                transactionHash = "demo_hash_9042"
            ),
            // ── Excess Reimbursement Earnings Link (Expense $60 linked to $75 Reimbursement) ──
            TransactionEntity(
                id = 9043L,
                amount = BigDecimal("60.00"),
                merchantName = "Offsite Team Lunch",
                category = "Food & Dining",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(6).withHour(13).withMinute(0),
                description = "Company offsite lunch eligible for fixed per-diem reimbursement",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                profileId = 2L,
                currency = currency,
                transactionHash = "demo_hash_9043"
            ),
            TransactionEntity(
                id = 9044L,
                amount = BigDecimal("75.00"),
                merchantName = "Company Meal Allowance Credit",
                category = "Reimbursement",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(4).withHour(11).withMinute(0),
                description = "Flat per-diem reimbursement ($15 earnings surplus)",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                profileId = 2L,
                currency = currency,
                transactionHash = "demo_hash_9044"
            ),
            // ── Loans (LENT + Repayment, BORROWED, and Split-Bill Loan Share) ──
            TransactionEntity(
                id = 9045L,
                amount = BigDecimal("120.00"),
                merchantName = "Ticketmaster Concert Tickets",
                category = "Entertainment",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(5).withHour(17).withMinute(0),
                description = "Front-row tickets bought for Sarah Jenkins",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                loanId = 5001L,
                currency = currency,
                transactionHash = "demo_hash_9045"
            ),
            TransactionEntity(
                id = 9046L,
                amount = BigDecimal("40.00"),
                merchantName = "Sarah Jenkins Partial Repayment",
                category = "Reimbursement",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(2).withHour(18).withMinute(30),
                description = "Partial repayment toward concert tickets loan",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                loanId = 5001L,
                currency = currency,
                transactionHash = "demo_hash_9046"
            ),
            TransactionEntity(
                id = 9047L,
                amount = BigDecimal("200.00"),
                merchantName = "Marcus Lee Shared Stay Advance",
                category = "Income",
                transactionType = TransactionType.INCOME,
                dateTime = now.minusDays(7).withHour(15).withMinute(0),
                description = "Borrowed from Marcus for weekend cabin booking",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                loanId = 5002L,
                currency = currency,
                transactionHash = "demo_hash_9047"
            ),
            TransactionEntity(
                id = 9048L,
                amount = BigDecimal("90.00"),
                merchantName = "Osteria Group Dinner",
                category = "Food & Dining",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(1).withHour(21).withMinute(0),
                description = "Group dinner with $30 split-bill share owed by Sarah Jenkins",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                lentSharesTotal = BigDecimal("30.00"),
                currency = currency,
                transactionHash = "demo_hash_9048"
            ),
            // ── Multi-currency & Transfer Pair Counterpart Leg ──
            TransactionEntity(
                id = 9049L,
                amount = BigDecimal("42.00"),
                merchantName = "Eurostar Rail",
                category = "Travel",
                transactionType = TransactionType.EXPENSE,
                dateTime = now.minusDays(8).withHour(14).withMinute(15),
                description = "Foreign-currency rail ticket",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                currency = if (currency.equals("EUR", ignoreCase = true)) "USD" else "EUR",
                transactionHash = "demo_hash_9049"
            ),
            TransactionEntity(
                id = 9050L,
                amount = BigDecimal("500.00"),
                merchantName = "Transfer from Checking",
                category = "Others",
                transactionType = TransactionType.TRANSFER,
                dateTime = now.minusDays(7).withHour(10).withMinute(1),
                description = "Paired savings inflow leg for #9010",
                bankName = "Ally High-Yield Savings",
                accountNumber = "8899",
                fromBankName = "Chase Total Checking",
                fromAccount = "4321",
                toBankName = "Ally High-Yield Savings",
                toAccount = "8899",
                transferPairId = "demo_transfer_pair_1",
                currency = currency,
                transactionHash = "demo_hash_9050"
            )
        ).toMutableList()

        // Append 12 months of tagged historical demo transactions so Financial Brain's
        // trailing baseline, Wants Wallet simulation, and Debt Recovery Coach work in Demo Mode.
        val firstOfCurrentMonth = now.toLocalDate().withDayOfMonth(1)
        var nextHistId = 9101L
        for (monthsAgo in 12 downTo 1) {
            val monthStart = firstOfCurrentMonth.minusMonths(monthsAgo.toLong())
            demoTransactions += TransactionEntity(
                id = nextHistId++,
                amount = BigDecimal("4800.00"),
                merchantName = "Tech Corp Payroll",
                category = "Salary",
                transactionType = TransactionType.INCOME,
                dateTime = monthStart.withDayOfMonth(1).atTime(9, 0),
                description = "Monthly salary direct deposit",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hist_${monthsAgo}_sal"
            )
            demoTransactions += TransactionEntity(
                id = nextHistId++,
                amount = BigDecimal("1450.00"),
                merchantName = "Metro Heights Realty",
                category = "Bills & Utilities",
                transactionType = TransactionType.EXPENSE,
                dateTime = monthStart.withDayOfMonth(3).atTime(10, 0),
                description = "Monthly apartment rent",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hist_${monthsAgo}_rent"
            )
            demoTransactions += TransactionEntity(
                id = nextHistId++,
                amount = BigDecimal("520.00"),
                merchantName = "Whole Foods Market",
                category = "Groceries",
                transactionType = TransactionType.EXPENSE,
                dateTime = monthStart.withDayOfMonth(11).atTime(17, 30),
                description = "Monthly groceries and essentials",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                currency = currency,
                transactionHash = "demo_hist_${monthsAgo}_groc"
            )
            demoTransactions += TransactionEntity(
                id = nextHistId++,
                amount = BigDecimal("720.00"),
                merchantName = if (monthsAgo % 2 == 0) "City Dining & Weekend Outings" else "Lounge & Travel Bookings",
                category = if (monthsAgo % 2 == 0) "Food & Dining" else "Entertainment",
                transactionType = TransactionType.EXPENSE,
                dateTime = monthStart.withDayOfMonth(18).atTime(20, 0),
                description = "Discretionary lifestyle spend",
                bankName = "Amex Gold Card",
                accountNumber = "1004",
                currency = currency,
                transactionHash = "demo_hist_${monthsAgo}_want"
            )
            demoTransactions += TransactionEntity(
                id = nextHistId++,
                amount = BigDecimal("750.00"),
                merchantName = "Vanguard S&P 500 Index SIP",
                category = "Investments",
                transactionType = TransactionType.INVESTMENT,
                dateTime = monthStart.withDayOfMonth(6).atTime(9, 30),
                description = "Automated monthly SIP investment",
                bankName = "Chase Total Checking",
                accountNumber = "4321",
                currency = currency,
                transactionHash = "demo_hist_${monthsAgo}_inv"
            )
            if (monthsAgo == 2) {
                demoTransactions += TransactionEntity(
                    id = nextHistId++,
                    amount = BigDecimal("4200.00"),
                    merchantName = "Studio Workstation & OLED Upgrade",
                    category = "Shopping",
                    transactionType = TransactionType.EXPENSE,
                    dateTime = monthStart.withDayOfMonth(22).atTime(15, 0),
                    description = "Major discretionary hardware purchase",
                    bankName = "Amex Gold Card",
                    accountNumber = "1004",
                    currency = currency,
                    transactionHash = "demo_hist_${monthsAgo}_bigwant"
                )
            }
        }

        // ── 3. Demo Splits (for Target Superstore #9002 & Hyatt #9016) ──
        val demoSplits = mapOf(
            9002L to listOf(
                TransactionSplitEntity(
                    id = 7001L,
                    transactionId = 9002L,
                    category = "Groceries",
                    amount = BigDecimal("82.50")
                ),
                TransactionSplitEntity(
                    id = 7002L,
                    transactionId = 9002L,
                    category = "Shopping",
                    amount = BigDecimal("42.30")
                ),
                TransactionSplitEntity(
                    id = 7003L,
                    transactionId = 9002L,
                    category = "Personal Care",
                    amount = BigDecimal("18.00")
                )
            ),
            9016L to listOf(
                TransactionSplitEntity(
                    id = 7004L,
                    transactionId = 9016L,
                    category = "Travel",
                    amount = BigDecimal("250.00")
                ),
                TransactionSplitEntity(
                    id = 7005L,
                    transactionId = 9016L,
                    category = "Food & Dining",
                    amount = BigDecimal("100.00")
                )
            )
        )

        // ── 4. Demo Links (Expense 9006 linked to 9007, and Expense 9016 linked to 9017 & 9018) ──
        val demoLinks = listOf(
            TransactionLinkEntity(
                id = 9501L,
                expenseId = 9006L,
                incomeId = 9007L,
                expenseAmount = BigDecimal("135.00"),
                incomeAmount = BigDecimal("135.00")
            ),
            TransactionLinkEntity(
                id = 9502L,
                expenseId = 9016L,
                incomeId = 9017L,
                expenseAmount = BigDecimal("150.00"),
                incomeAmount = BigDecimal("150.00")
            ),
            TransactionLinkEntity(
                id = 9503L,
                expenseId = 9016L,
                incomeId = 9018L,
                expenseAmount = BigDecimal("100.00"),
                incomeAmount = BigDecimal("100.00")
            ),
            TransactionLinkEntity(
                id = 9504L,
                expenseId = 9043L,
                incomeId = 9044L,
                expenseAmount = BigDecimal("60.00"),
                incomeAmount = BigDecimal("60.00")
            )
        )

        // ── 5. Demo Subscriptions ──
        val demoSubs = listOf(
            SubscriptionEntity(
                id = 6001L,
                merchantName = "Netflix 4K Premium",
                amount = BigDecimal("22.99"),
                nextPaymentDate = LocalDate.now().plusDays(16),
                state = SubscriptionState.ACTIVE,
                bankName = "Amex Gold Card",
                accountLast4 = "1004",
                category = "Entertainment"
            ),
            SubscriptionEntity(
                id = 6002L,
                merchantName = "Spotify Family",
                amount = BigDecimal("16.99"),
                nextPaymentDate = LocalDate.now().plusDays(12),
                state = SubscriptionState.ACTIVE,
                bankName = "Amex Gold Card",
                accountLast4 = "1004",
                category = "Entertainment"
            ),
            SubscriptionEntity(
                id = 6003L,
                merchantName = "Equinox Gym Membership",
                amount = BigDecimal("55.00"),
                nextPaymentDate = LocalDate.now().plusDays(20),
                state = SubscriptionState.ACTIVE,
                bankName = "Chase Total Checking",
                accountLast4 = "4321",
                category = "Healthcare"
            )
        )

        // ── 6. Demo Tags ──
        val demoTags = mutableMapOf(
            9001L to listOf("Personal", "NEEDS"),
            9002L to listOf("NEEDS"),
            9003L to listOf("NEEDS"),
            9004L to listOf("NEEDS"),
            9005L to listOf("Personal", "WANTS"),
            9006L to listOf("Business", "Tax-Deductible", "WANTS"),
            9007L to listOf("Business"),
            9009L to listOf("Business", "Retainer"),
            9014L to listOf("WANTS"),
            9015L to listOf("WANTS"),
            9016L to listOf("Business", "Travel", "WANTS"),
            9017L to listOf("Refund"),
            9018L to listOf("Reimbursement"),
            9019L to listOf("Savings"),
            9020L to listOf("Rewards"),
            9025L to listOf("NEEDS"),
            9026L to listOf("WANTS"),
            9027L to listOf("Career", "NEEDS"),
            9028L to listOf("NEEDS"),
            9029L to listOf("NEEDS"),
            9030L to listOf("Tax", "NEEDS"),
            9031L to listOf("Tech", "WANTS"),
            9032L to listOf("WANTS"),
            9042L to listOf("WANTS"),
            9043L to listOf("Business", "WANTS"),
            9045L to listOf("WANTS"),
            9048L to listOf("Social", "WANTS"),
            9049L to listOf("Travel", "WANTS")
        )
        val needsNames = DefaultCategoryData.ALL.filter { it.defaultTag == "NEEDS" }.map { it.name }.toSet()
        val wantsNames = DefaultCategoryData.ALL.filter { it.defaultTag == "WANTS" }.map { it.name }.toSet()
        demoTransactions.filter { it.id >= 9101L }.forEach { txn ->
            when {
                txn.category in needsNames || txn.category == "Rent & Housing" -> demoTags[txn.id] = listOf("NEEDS")
                txn.category in wantsNames -> demoTags[txn.id] = listOf("WANTS")
            }
        }

        // ── 7. Demo Locations ──
        val demoLocations = mapOf(
            9001L to TransactionLocationEntity(id = 17001L, transactionId = 9001L, latitude = 37.7897, longitude = -122.4014, accuracy = 12f, createdAt = now),
            9002L to TransactionLocationEntity(id = 17002L, transactionId = 9002L, latitude = 37.7841, longitude = -122.4038, accuracy = 15f, createdAt = now),
            9016L to TransactionLocationEntity(id = 17003L, transactionId = 9016L, latitude = 40.7527, longitude = -73.9772, accuracy = 10f, createdAt = now)
        )

        // ── 8. Demo Groups, Loans, Goals, Budgets, Cards & Recurring Templates ──
        val demoGroups = listOf(
            TransactionGroupEntity(id = 4001L, name = "Q4 Business Trip", note = "Reimbursable summit stay and client dinners", createdAt = now.minusDays(5), updatedAt = now),
            TransactionGroupEntity(id = 4002L, name = "Home & Utilities", note = "Monthly household essentials", createdAt = now.minusDays(4), updatedAt = now)
        )

        val demoLoans = listOf(
            LoanEntity(
                id = 5001L,
                personName = "Sarah Jenkins",
                direction = LoanDirection.LENT,
                originalAmount = BigDecimal("150.00"),
                remainingAmount = BigDecimal("110.00"),
                currency = currency,
                status = LoanStatus.ACTIVE,
                note = "Concert tickets ($120) + split dinner share ($30), $40 repaid",
                createdAt = now.minusDays(5),
                updatedAt = now
            ),
            LoanEntity(
                id = 5002L,
                personName = "Marcus Lee",
                direction = LoanDirection.BORROWED,
                originalAmount = BigDecimal("200.00"),
                remainingAmount = BigDecimal("200.00"),
                currency = currency,
                status = LoanStatus.ACTIVE,
                note = "Cabin stay advance",
                createdAt = now.minusDays(7),
                updatedAt = now
            )
        )

        val demoLoanShares = listOf(
            LoanShareEntity(id = 5501L, transactionId = 9048L, loanId = 5001L, amount = BigDecimal("30.00"), createdAt = now.minusDays(1))
        )

        val demoGoals = listOf(
            GoalEntity(
                id = 3001L,
                uid = "demo-goal-emergency",
                name = "Emergency Fund",
                targetAmount = BigDecimal("10000.00"),
                currency = currency,
                dueDate = LocalDate.now().plusMonths(6),
                color = "#2E7D32",
                alreadySaved = BigDecimal("4500.00"),
                createdAt = now.minusMonths(2),
                updatedAt = now
            ),
            GoalEntity(
                id = 3002L,
                uid = "demo-goal-portfolio",
                name = "Index Portfolio Milestone",
                targetAmount = BigDecimal("50000.00"),
                currency = currency,
                dueDate = LocalDate.now().plusMonths(12),
                color = "#1565C0",
                alreadySaved = BigDecimal("31850.00"),
                createdAt = now.minusMonths(3),
                updatedAt = now
            )
        )

        val demoGoalContributions = listOf(
            GoalContributionEntity(
                id = 3501L,
                uid = "demo-goal-contrib-1",
                goalId = 3001L,
                amount = BigDecimal("500.00"),
                date = LocalDate.now().minusDays(7),
                note = "Automated checking-to-savings contribution",
                transactionId = 9010L,
                createdAt = now.minusDays(7),
                updatedAt = now
            ),
            GoalContributionEntity(
                id = 3502L,
                uid = "demo-goal-contrib-2",
                goalId = 3002L,
                amount = BigDecimal("600.00"),
                date = LocalDate.now().minusDays(10),
                note = "Monthly S&P 500 SIP",
                transactionId = 9012L,
                createdAt = now.minusDays(10),
                updatedAt = now
            )
        )

        val monthStart = LocalDate.now().withDayOfMonth(1)
        val monthEnd = monthStart.withDayOfMonth(monthStart.lengthOfMonth())
        val demoBudgets = listOf(
            BudgetEntity(
                id = 2001L,
                name = "Monthly Living & Spending",
                limitAmount = BigDecimal("3200.00"),
                periodType = BudgetPeriodType.MONTHLY,
                startDate = monthStart,
                endDate = monthEnd,
                monthStartDay = 1,
                currency = currency,
                includeAllCategories = true,
                color = "#1565C0"
            ),
            BudgetEntity(
                id = 2002L,
                name = "Dining & Entertainment",
                limitAmount = BigDecimal("500.00"),
                periodType = BudgetPeriodType.MONTHLY,
                startDate = monthStart,
                endDate = monthEnd,
                monthStartDay = 1,
                currency = currency,
                includeAllCategories = false,
                color = "#FC8019"
            )
        )
        val demoBudgetCategories = listOf(
            BudgetCategoryEntity(id = 2501L, budgetId = 2002L, categoryName = "Food & Dining", budgetAmount = BigDecimal("300.00")),
            BudgetCategoryEntity(id = 2502L, budgetId = 2002L, categoryName = "Entertainment", budgetAmount = BigDecimal("200.00"))
        )

        val demoCards = listOf(
            CardEntity(
                id = 6501L,
                cardLast4 = "1004",
                cardType = CardType.CREDIT,
                bankName = "Amex Gold Card",
                accountLast4 = null,
                nickname = "Amex Gold",
                lastBalance = BigDecimal("-384.50"),
                lastBalanceDate = now,
                currency = currency
            ),
            CardEntity(
                id = 6502L,
                cardLast4 = "4321",
                cardType = CardType.DEBIT,
                bankName = "Chase Total Checking",
                accountLast4 = "4321",
                nickname = "Chase Checking Debit",
                lastBalance = BigDecimal("4250.75"),
                lastBalanceDate = now,
                currency = currency
            )
        )

        val demoRecurring = listOf(
            RecurringTransactionEntity(
                id = 6801L,
                uid = "demo-recurring-cleaner",
                merchantName = "Weekly Home Cleaner",
                amount = BigDecimal("40.00"),
                currency = currency,
                category = "Others",
                transactionType = TransactionType.EXPENSE,
                frequency = RecurringFrequency.WEEKLY,
                dayOfWeek = 6,
                nextDueDate = LocalDate.now().plusDays(3),
                isActive = true,
                note = "Scheduled cash template"
            )
        )

        _accounts.value = demoAccounts
        _transactions.value = demoTransactions
        _splits.value = demoSplits
        _links.value = demoLinks
        _subscriptions.value = demoSubs
        _tags.value = demoTags
        _locations.value = demoLocations
        _groups.value = demoGroups
        _loans.value = demoLoans
        _loanShares.value = demoLoanShares
        _goals.value = demoGoals
        _goalContributions.value = demoGoalContributions
        _budgets.value = demoBudgets
        _budgetCategories.value = demoBudgetCategories
        _cards.value = demoCards
        _recurringTransactions.value = demoRecurring
    }

    // ── Queries & Flow Adapters ──

    fun observeTransactionsWithSplits(
        predicate: (TransactionEntity) -> Boolean = { true }
    ): Flow<List<TransactionWithSplits>> {
        return combine(_transactions, _splits) { txns, splitsMap ->
            txns.filter { !it.isDeleted && it.duplicateOfId == null && predicate(it) }.map { txn ->
                TransactionWithSplits(
                    transaction = txn,
                    splits = splitsMap[txn.id] ?: emptyList()
                )
            }
        }
    }

    fun getTransactionWithSplits(transactionId: Long): Flow<TransactionWithSplits?> {
        return combine(_transactions, _splits) { txns, splitsMap ->
            val txn = txns.firstOrNull { it.id == transactionId && !it.isDeleted } ?: return@combine null
            TransactionWithSplits(
                transaction = txn,
                splits = splitsMap[txn.id] ?: emptyList()
            )
        }
    }

    fun getTransactionById(transactionId: Long): TransactionEntity? {
        return _transactions.value.firstOrNull { it.id == transactionId && !it.isDeleted }
    }

    fun getSplitsForTransaction(transactionId: Long): Flow<List<TransactionSplitEntity>> {
        return _splits.map { it[transactionId] ?: emptyList() }
    }

    fun updateTransaction(transaction: TransactionEntity) {
        _transactions.value = _transactions.value.map {
            if (it.id == transaction.id) transaction.copy(updatedAt = LocalDateTime.now()) else it
        }
    }

    fun markTagsReviewed(ids: List<Long>) {
        if (ids.isEmpty()) return
        val idSet = ids.toSet()
        _transactions.value = _transactions.value.map {
            if (it.id in idSet) it.copy(isTagReviewed = true) else it
        }
    }

    fun markTagsReviewedBetween(start: LocalDateTime, endExclusive: LocalDateTime) {
        _transactions.value = _transactions.value.map {
            if (!it.isDeleted &&
                (it.transactionType == TransactionType.EXPENSE || it.transactionType == TransactionType.CREDIT) &&
                !it.isTagReviewed &&
                !it.dateTime.isBefore(start) &&
                it.dateTime.isBefore(endExclusive)
            ) {
                it.copy(isTagReviewed = true)
            } else {
                it
            }
        }
    }

    fun deleteTransaction(transactionId: Long) {
        _transactions.value = _transactions.value.map {
            if (it.id == transactionId) it.copy(isDeleted = true, updatedAt = LocalDateTime.now()) else it
        }
    }

    fun insertTransaction(transaction: TransactionEntity): Long {
        val newId = (_transactions.value.maxOfOrNull { it.id } ?: 9000L) + 1
        val newTxn = transaction.copy(id = newId, createdAt = LocalDateTime.now(), updatedAt = LocalDateTime.now())
        _transactions.value = listOf(newTxn) + _transactions.value
        return newId
    }

    fun saveSplits(transactionId: Long, newSplits: List<TransactionSplitEntity>) {
        val current = _splits.value.toMutableMap()
        current[transactionId] = newSplits
        _splits.value = current
    }

    fun saveTags(transactionId: Long, tagNames: List<String>) {
        val current = _tags.value.toMutableMap()
        current[transactionId] = tagNames
        _tags.value = current
    }

    fun removeSplits(transactionId: Long) {
        val current = _splits.value.toMutableMap()
        current.remove(transactionId)
        _splits.value = current
    }

    // ── Linked Transactions ──

    fun getLinksForTransaction(transactionId: Long): Flow<List<TransactionLinkEntity>> {
        return _links.map { list ->
            list.filter { it.expenseId == transactionId || it.incomeId == transactionId }
        }
    }

    fun getLinkedTransactions(transactionId: Long): Flow<List<TransactionEntity>> {
        return combine(_links, _transactions) { linksList, txnsList ->
            val relatedIds = linksList.mapNotNull { link ->
                when (transactionId) {
                    link.expenseId -> link.incomeId
                    link.incomeId -> link.expenseId
                    else -> null
                }
            }.toSet()
            txnsList.filter { it.id in relatedIds && !it.isDeleted }
        }
    }

    fun observeLinkedSummaryMap(): Flow<Map<Long, LinkedTransactionSummary>> {
        return _links.map { linksList ->
            val summaryMap = mutableMapOf<Long, LinkedTransactionSummary>()
            for (link in linksList) {
                val expenseSummary = summaryMap.getOrPut(link.expenseId) {
                    LinkedTransactionSummary(link.expenseId)
                }
                summaryMap[link.expenseId] = expenseSummary.copy(
                    totalExpenseOffset = expenseSummary.totalExpenseOffset + link.expenseAmount,
                    linkCount = expenseSummary.linkCount + 1
                )

                val incomeSummary = summaryMap.getOrPut(link.incomeId) {
                    LinkedTransactionSummary(link.incomeId)
                }
                summaryMap[link.incomeId] = incomeSummary.copy(
                    totalIncomeOffset = incomeSummary.totalIncomeOffset + link.incomeAmount,
                    linkCount = incomeSummary.linkCount + 1
                )
            }
            summaryMap
        }
    }

    fun observeSummaryForTransaction(transactionId: Long): Flow<LinkedTransactionSummary?> {
        return observeLinkedSummaryMap().map { it[transactionId] }
    }

    fun calculateSuggestedAmounts(
        current: TransactionEntity,
        candidate: TransactionEntity
    ): Pair<BigDecimal, BigDecimal> {
        val minAmt = current.amount.min(candidate.amount)
        return Pair(minAmt, minAmt)
    }

    fun addLink(link: TransactionLinkEntity): TransactionLinkEntity {
        val nextId = (_links.value.maxOfOrNull { it.id } ?: 6000L) + 1L
        val stored = if (link.id == 0L) link.copy(id = nextId) else link
        _links.value = _links.value + stored
        return stored
    }

    fun removeLink(linkId: Long) {
        _links.value = _links.value.filterNot { it.id == linkId }
    }

    // ── Monthly Totals ──

    fun getCurrentMonthBreakdown(): Flow<TransactionRepository.MonthlyBreakdown> {
        return _transactions.map { list ->
            val active = list.filter { !it.isDeleted && it.duplicateOfId == null && !it.excludedFromAnalytics }
            val expense = active
                .filter { it.transactionType == TransactionType.EXPENSE }
                .fold(BigDecimal.ZERO) { acc, tx -> acc.add(tx.amount) }
            val income = active
                .filter { it.transactionType == TransactionType.INCOME }
                .fold(BigDecimal.ZERO) { acc, tx -> acc.add(tx.amount) }
            TransactionRepository.MonthlyBreakdown(total = income - expense, income = income, expenses = expense)
        }
    }
}
