import Foundation
import Shared

struct BudgetItem: Identifiable {
    let id: Int64
    let name: String
    let limitMinor: Int64
    let spentMinor: Int64
    let periodType: String
    let groupType: String
    let currency: String
    let isActive: Bool
    let categoryBreakdowns: [BudgetCategoryBreakdown]
    var startEpochMillis: Int64 = 0
    var endEpochMillis: Int64 = 0
    /// From shared, so Home and the budget screens round the same way.
    var percentUsed: Int = 0
    var baseLimitMinor: Int64?
    var rolloverMinor: Int64 = 0
    var repeatAnchor: Int?
    var rolloverEnabled = false
    var weekendRegion = ""

    var configuredLimitMinor: Int64 { baseLimitMinor ?? limitMinor }

    var progress: Double {
        guard limitMinor > 0 else { return rolloverMinor < 0 ? 1 : 0 }
        return Double(spentMinor) / Double(limitMinor)
    }

    var remainingMinor: Int64 {
        max(0, limitMinor - spentMinor)
    }

    func period(now: Date = Date(), calendar: Calendar = .current) -> SpendingPeriod {
        guard startEpochMillis > 0, endEpochMillis > startEpochMillis, endEpochMillis != .max else {
            return .month(containing: now, calendar: calendar)
        }
        return SpendingPeriod(startEpochMillis: startEpochMillis, endEpochMillis: endEpochMillis)
    }
}

struct BudgetSpendPace {
    let remainingDays: Int
    let allowanceMinor: Int64
    let projectedMinor: Int64

    /// Days come from the calendar so a clock change doesn't drop a day from a budget.
    /// The last day still has an allowance; past and future windows have no running pace.
    init?(budget: BudgetItem, spentToDate: Int64, today: Date, calendar: Calendar) {
        let span = budget.period(now: today, calendar: calendar)
        guard span.contains(epochMillis: today.epochMillis) else { return nil }
        func midday(_ date: Date) -> Date {
            calendar.date(bySettingHour: 12, minute: 0, second: 0, of: date) ?? date
        }
        let endDay = midday(span.end.addingTimeInterval(-1))
        let totalDays = max(1, (calendar.dateComponents([.day], from: midday(span.start), to: endDay).day ?? 0) + 1)
        let remaining = max(1, (calendar.dateComponents([.day], from: midday(today), to: endDay).day ?? 0) + 1)
        let elapsed = max(1, totalDays - remaining + 1)
        let spent = max(0, spentToDate)
        remainingDays = remaining
        allowanceMinor = max(0, budget.limitMinor - spent) / Int64(remaining)
        var scaled = Decimal(spent) * Decimal(totalDays) / Decimal(elapsed)
        var integral = Decimal()
        NSDecimalRound(&integral, &scaled, 0, .down)
        projectedMinor = integral >= Decimal(Int64.max) ? .max : NSDecimalNumber(decimal: integral).int64Value
    }
}

struct BudgetBucket: Identifiable {
    enum ID: Hashable {
        case category(String)
        case transactionType(String)
    }

    static let investments = BudgetBucket(categoryName: "Investments", matchType: "INVESTMENT")

    let categoryName: String
    var matchType: String? = nil

    var id: ID {
        matchType.map(ID.transactionType) ?? .category(categoryName)
    }

    var isInvestment: Bool { matchType == "INVESTMENT" }

    func sharedLimit(_ amountMinor: Int64) -> SharedBudgetCategoryBreakdown {
        SharedBudgetCategoryBreakdown(categoryName: categoryName, limitMinor: amountMinor, spentMinor: 0, matchType: matchType)
    }
}

struct BudgetCategoryBreakdown: Identifiable {
    var id: BudgetBucket.ID { bucket.id }
    var bucket: BudgetBucket { BudgetBucket(categoryName: categoryName, matchType: matchType) }

    let categoryName: String
    let limitMinor: Int64
    let spentMinor: Int64
    var percentUsed: Int = 0
    var matchType: String? = nil

    var progress: Double {
        guard limitMinor > 0 else { return 0 }
        return Double(spentMinor) / Double(limitMinor)
    }
}

@MainActor
class BudgetViewModel: ObservableObject {
    private let facade = PennyWiseSharedFacade.companion.shared

    @Published var budgets: [BudgetItem] = []
    @Published var selectedBudget: BudgetItem?
    @Published private(set) var spendPace: BudgetSpendPace?
    @Published var categories: [String] = []
    @Published private(set) var categoryTree = CategoryTree()

    func history(for id: Int64) async -> [BudgetItem] {
        let facade = self.facade
        let items = await Task.detached {
            facade.getBudgetHistory(budgetId: id)
        }.value
        return items.map(mapBudget)
    }

    func loadBudgets() {
        let shared = facade.getAllBudgets()
        budgets = shared.map { mapBudget($0) }
    }

    func loadBudgetDetail(id: Int64) {
        let budget = facade.getBudgetDetail(budgetId: id).map(mapBudget)
        selectedBudget = budget
        guard let budget else {
            spendPace = nil
            return
        }
        let now = Date()
        let calendar = Calendar.current
        let span = budget.period(now: now, calendar: calendar)
        guard span.contains(epochMillis: now.epochMillis) else {
            spendPace = nil
            return
        }
        let elapsed = SpendingPeriod(
            startEpochMillis: span.startEpochMillis,
            endEpochMillis: min(SpendingPeriod.day(containing: now, calendar: calendar).endEpochMillis, span.endEpochMillis)
        )
        spendPace = facade.getBudgetSpending(budgetId: id, period: elapsed).flatMap { spent in
            BudgetSpendPace(budget: budget, spentToDate: spent.int64Value, today: now, calendar: calendar)
        }
        let now = Date()
        let calendar = Calendar.current
        let span = budget.period(now: now, calendar: calendar)
        guard span.contains(epochMillis: now.epochMillis) else {
            spendPace = nil
            return
        }
        let elapsed = SpendingPeriod(
            startEpochMillis: span.startEpochMillis,
            endEpochMillis: min(SpendingPeriod.day(containing: now, calendar: calendar).endEpochMillis, span.endEpochMillis)
        )
        let categories = Set(budget.categoryBreakdowns.map(\.categoryName))
        let rows = PeriodSpending.shared.categoryRows(rows: facade.getPeriodTotals(period: elapsed).spendRows).filter {
            $0.currency == budget.currency && (categories.isEmpty || categories.contains($0.category))
        }
        let spent = Dictionary(grouping: rows, by: \.category).values.reduce(Int64(0)) { total, entries in
            let categorySpent = entries.compactMap { PeriodSpending.shared.spendMinor(row: $0, includeCardSpend: false)?.int64Value }
                .reduce(Int64(0), +)
            return total + max(0, categorySpent)
        }
        spendPace = BudgetSpendPace(budget: budget, spentToDate: spent, today: now, calendar: calendar)
    }

    func loadCategories() {
        categoryTree = CategoryTree(facade.getAllCategories())
        categories = categoryTree.ordered.map(\.name)
    }

    func createBudget(
        name: String,
        limitMinor: Int64,
        periodType: String,
        startEpochMillis: Int64,
        endEpochMillis: Int64,
        groupType: String,
        currency: String,
        categoryLimits: [(BudgetBucket, Int64)],
        repeatAnchor: Int?,
        rolloverEnabled: Bool,
        weekendRegion: String
    ) -> Bool {
        let breakdowns = categoryLimits.map { bucket, amount in bucket.sharedLimit(amount) }
        let result = facade.createBudget(
            name: name,
            limitMinor: limitMinor,
            periodType: periodType,
            startEpochMillis: startEpochMillis,
            endEpochMillis: endEpochMillis,
            groupType: groupType,
            currency: currency,
            categoryLimits: breakdowns,
            repeatAnchor: repeatAnchor.map { KotlinInt(value: Int32($0)) },
            rolloverEnabled: rolloverEnabled,
            weekendRegion: weekendRegion
        )
        if result > 0 {
            loadBudgets()
            return true
        }
        return false
    }

    func updateBudget(
        id: Int64,
        name: String,
        limitMinor: Int64,
        periodType: String,
        startEpochMillis: Int64,
        endEpochMillis: Int64,
        groupType: String,
        currency: String,
        categoryLimits: [(BudgetBucket, Int64)],
        repeatAnchor: Int?,
        rolloverEnabled: Bool,
        weekendRegion: String
    ) -> Bool {
        let breakdowns = categoryLimits.map { bucket, amount in bucket.sharedLimit(amount) }
        let success = facade.updateBudget(
            id: id,
            name: name,
            limitMinor: limitMinor,
            periodType: periodType,
            startEpochMillis: startEpochMillis,
            endEpochMillis: endEpochMillis,
            groupType: groupType,
            currency: currency,
            categoryLimits: breakdowns,
            repeatAnchor: repeatAnchor.map { KotlinInt(value: Int32($0)) },
            rolloverEnabled: rolloverEnabled,
            weekendRegion: weekendRegion
        )
        if success {
            loadBudgets()
        }
        return success
    }

    func deleteBudget(id: Int64) -> Bool {
        let success = facade.deleteBudget(id: id)
        if success {
            loadBudgets()
        }
        return success
    }

    private func mapBudget(_ shared: SharedBudgetItem) -> BudgetItem {
        BudgetItem(
            id: shared.id,
            name: shared.name,
            limitMinor: shared.limitMinor,
            spentMinor: shared.spentMinor,
            periodType: shared.periodType,
            groupType: shared.groupType,
            currency: shared.currency,
            isActive: shared.isActive,
            categoryBreakdowns: shared.categoryBreakdowns.map { cat in
                BudgetCategoryBreakdown(
                    categoryName: cat.categoryName,
                    limitMinor: cat.limitMinor,
                    spentMinor: cat.spentMinor,
                    percentUsed: Int(cat.percentUsed),
                    matchType: cat.matchType
                )
            },
            startEpochMillis: shared.startEpochMillis,
            endEpochMillis: shared.endEpochMillis,
            percentUsed: Int(shared.percentUsed),
            baseLimitMinor: shared.baseLimitMinor,
            rolloverMinor: shared.rolloverMinor,
            repeatAnchor: shared.repeatAnchor.map { Int($0.int32Value) },
            rolloverEnabled: shared.rolloverEnabled,
            weekendRegion: shared.weekendRegion
        )
    }
}
