import Foundation
import Shared

@MainActor
class HomeViewModel: ObservableObject {
    let facade = PennyWiseSharedFacade.companion.shared

    @Published var categories: [String] = []
    @Published var recentTransactions: [SharedRecentTransactionItem] = []
    @Published var transactionCount: Int = 0
    @Published var subscriptionCount: Int = 0
    /// Active subscriptions' monthly cost, one entry per currency.
    @Published var subscriptionTotals: [CurrencyTotal] = []
    /// Active subscriptions due in the next 30 days (and overdue ones), per currency.
    @Published var upcomingBills: UpcomingBills?
    @Published var budgetCount: Int = 0
    @Published var accountCount: Int = 0
    /// This month's totals in the display currency; currencies without a
    /// stored rate stay as their own lines (never summed in).
    @Published var monthlyIncome: ConvertedTotal?
    @Published var monthlyExpense: ConvertedTotal?
    @Published var monthlyNet: ConvertedTotal?
    @Published var budgets: [SharedBudgetItem] = []
    @Published var accounts: [SharedAccountItem] = []
    /// Open savings goals; Home shows them only when there is one.
    @Published var goals: [SharedGoalItem] = []
    @Published var errorMessage: String?
    @Published var importResultText: String?

    func loadHome() {
        let snapshot = facade.initializeAndLoadHome()
        apply(snapshot: snapshot)
        budgets = facade.getAllBudgets()
        accounts = facade.getAllAccounts()
        goals = facade.getGoals().filter { !$0.isArchived }
        let subs = facade.getAllSubscriptions()
        subscriptionTotals = MoneyTotals.shared.activeSubscriptionTotals(subscriptions: subs)
        upcomingBills = UpcomingBills.companion.from(
            subscriptions: subs,
            window: SpendingPeriod.days(UpcomingBillsCard.windowDays)
        )
    }

    func addTransaction(
        merchantName: String,
        category: String,
        amountMinor: Int64,
        note: String?,
        currency: String,
        transactionType: String,
        occurredAt: Date,
        bankName: String?,
        accountLast4: String?
    ) {
        let snapshot = facade.addTransactionAndLoadHome(
            merchantName: merchantName,
            category: category,
            amountMinor: amountMinor,
            note: note,
            currency: currency,
            transactionType: transactionType,
            occurredAtEpochMillis: occurredAt.epochMillis,
            bankName: bankName,
            accountLast4: accountLast4
        )
        apply(snapshot: snapshot)
    }

    func updateTransaction(
        id: Int64,
        merchantName: String,
        category: String,
        amountMinor: Int64,
        note: String?,
        currency: String,
        transactionType: String,
        occurredAt: Date,
        bankName: String?,
        accountLast4: String?
    ) {
        let snapshot = facade.updateTransactionAndLoadHome(
            transactionId: id,
            merchantName: merchantName,
            category: category,
            amountMinor: amountMinor,
            note: note,
            currency: currency,
            transactionType: transactionType,
            occurredAtEpochMillis: occurredAt.epochMillis,
            bankName: bankName,
            accountLast4: accountLast4
        )
        apply(snapshot: snapshot)
    }

    func importStatementText(_ text: String) {
        let snapshot = facade.importStatementTextAndLoadHome(statementText: text)
        apply(snapshot: snapshot)
    }

    func addSubscription(merchantName: String, amountMinor: Int64, category: String, currency: String) {
        let snapshot = facade.addSubscriptionAndLoadHome(
            merchantName: merchantName,
            amountMinor: amountMinor,
            category: category,
            currency: currency
        )
        apply(snapshot: snapshot)
    }

    func deleteTransaction(id: Int64) {
        _ = facade.deleteTransaction(transactionId: id)
        loadHome()
    }

    private func apply(snapshot: SharedHomeSnapshot) {
        let snapshotCategories = snapshot.categories
        categories = snapshotCategories.isEmpty ? ["Others"] : snapshotCategories
        recentTransactions = snapshot.recentTransactions
        transactionCount = Int(snapshot.transactionCount)
        subscriptionCount = Int(snapshot.subscriptionCount)
        budgetCount = Int(snapshot.budgetCount)
        accountCount = Int(snapshot.accountCount)
        // This month in the device calendar, counted by the shared rule Analytics,
        // budgets and the chat use, so all of them show the same figure.
        let month = facade.getPeriodTotals(period: SpendingPeriod.month())
        let converter = facade.currencyConverter(baseCurrency: CurrencyManager.shared.displayCurrency)
        let totals = converter.totalsOf(period: month)
        monthlyIncome = totals.income
        monthlyExpense = totals.spent
        monthlyNet = totals.net
        errorMessage = snapshot.lastError
        if snapshot.lastImportParsed > 0 {
            importResultText = "Imported \(snapshot.lastImportImported)/\(snapshot.lastImportParsed), skipped \(snapshot.lastImportSkipped)"
        } else {
            importResultText = nil
        }
    }
}
