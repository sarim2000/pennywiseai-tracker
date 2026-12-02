import Shared
import SwiftUI

enum AnalyticsPeriod: String, CaseIterable {
    case thisMonth = "This Month"
    case lastMonth = "Last Month"
    case threeMonths = "3 Months"
    case sixMonths = "6 Months"
    case twelveMonths = "12 Months"
    case allTime = "All Time"

    /// Bar width for Spending Trends: daily bars across months are hairlines.
    var chartBucket: Calendar.Component {
        switch self {
        case .thisMonth, .lastMonth: return .day
        case .threeMonths: return .weekOfYear
        case .sixMonths, .twelveMonths, .allTime: return .month
        }
    }

    /// [start, end): the end is never counted. The two month periods are whole months in
    /// the device calendar, the same "this month" Home and the chat total.
    var period: SpendingPeriod {
        let calendar = Calendar.current
        let now = Date()
        let startOfTomorrow = calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: now))!
        let span = { (start: Date) in SpendingPeriod(startEpochMillis: start.epochMillis, endEpochMillis: startOfTomorrow.epochMillis) }

        switch self {
        case .thisMonth:
            return SpendingPeriod.month(containing: now, calendar: calendar)
        case .lastMonth:
            let thisMonth = SpendingPeriod.month(containing: now, calendar: calendar)
            return SpendingPeriod.month(containing: thisMonth.start.addingTimeInterval(-1), calendar: calendar)
        case .threeMonths:
            return span(calendar.date(byAdding: .month, value: -3, to: now)!)
        case .sixMonths:
            return span(calendar.date(byAdding: .month, value: -6, to: now)!)
        case .twelveMonths:
            return span(calendar.date(byAdding: .month, value: -12, to: now)!)
        case .allTime:
            return span(Date(timeIntervalSince1970: 0))
        }
    }
}

/// What the charts below the summary total. There is no "everything" view:
/// adding salary or a transfer into a spending chart is meaningless.
/// Expense comes first: it is the spend Home, budgets and the summary count.
enum AnalyticsTypeFilter: String, CaseIterable {
    case expense = "Expense"
    case spending = "Spending"
    case income = "Income"

    /// What `row` adds to this chip's figures, or nil when the chip leaves it out. A refund
    /// counts negative under the two spend chips (it comes off its category) and is not income.
    func signedMinor(_ row: SharedRecentTransactionItem) -> Int64? {
        let rule = PeriodSpending.shared
        switch self {
        case .expense: return rule.spendMinor(row: row, includeCardSpend: false)?.int64Value
        // Expense + card spend, like Android's Spending view.
        case .spending: return rule.spendMinor(row: row, includeCardSpend: true)?.int64Value
        case .income: return rule.countsAsIncome(row: row) ? row.amountMinor : nil
        }
    }

    func includes(_ row: SharedRecentTransactionItem) -> Bool {
        signedMinor(row) != nil
    }
}

struct CategoryBreakdownItem: Identifiable {
    let id = UUID()
    let name: String
    /// Signed: refunds beyond a category's spend leave it below zero.
    let totalMinor: Int64
    let count: Int
    /// Share of the positive categories' total; 0 for a category at or below zero.
    let percentage: Double
    /// Distinct per slice so the donut never shows two near-identical greens.
    let color: Color
}

struct DailySpendingItem: Identifiable {
    let id = UUID()
    let date: Date
    let totalMinor: Int64
}

struct MerchantRankingItem: Identifiable {
    let id = UUID()
    let name: String
    let totalMinor: Int64
    let count: Int
}

/// Totals are in the display currency; currencies with no stored rate are
/// carried as their own lines on each ConvertedTotal, never summed in.
struct AnalyticsSummaryData {
    /// Spend as Home counts it (shared PeriodSpending): no transfers, investments or card spend.
    let totalSpending: ConvertedTotal
    /// INCOME transactions only.
    let income: ConvertedTotal
    let net: ConvertedTotal
    /// Rows the selected chip counts.
    let transactionCount: Int
    /// Whether the period has any row at all: the summary shows even when the chip has
    /// none (a month with only income still has income and net to show).
    let periodHasRows: Bool
    let dailyAverageMinor: Int64
    let topCategoryName: String?
    let topCategoryIcon: String?
    /// Spending change vs the equal-length window immediately before this
    /// period (Android's "vs previous period" badge). Nil when there is no
    /// baseline (All Time, or an empty previous window).
    let spendingTrendPct: Int?
}

@MainActor
class AnalyticsViewModel: ObservableObject {
    private let facade = PennyWiseSharedFacade.companion.shared

    @Published var selectedPeriod: AnalyticsPeriod = .thisMonth
    @Published var selectedTypeFilter: AnalyticsTypeFilter = .expense
    @Published var isLoading = false

    @Published var summary: AnalyticsSummaryData?
    @Published var categoryBreakdown: [CategoryBreakdownItem] = []
    @Published var dailySpending: [DailySpendingItem] = []
    @Published var chartBucket: Calendar.Component = .day
    @Published var merchantRanking: [MerchantRankingItem] = []
    /// The period's transactions after the type-filter chip — kept so category
    /// and merchant rows can drill through to their underlying transactions.
    @Published var periodTransactions: [SharedRecentTransactionItem] = []

    func loadAnalytics() {
        isLoading = true
        let period = selectedPeriod.period
        // The days so far: a running month's average and comparison count only those.
        let startOfTomorrow = Calendar.current.date(byAdding: .day, value: 1, to: Calendar.current.startOfDay(for: Date()))!
        let elapsedEnd = min(period.end, startOfTomorrow)

        // One fetch: the summary always needs both sides (income vs spend),
        // the lists then apply the chip in memory.
        let totals = facade.getPeriodTotals(period: period)
        let filtered = totals.rows.filter { selectedTypeFilter.includes($0) }
        periodTransactions = filtered

        let converter = facade.currencyConverter(baseCurrency: CurrencyManager.shared.displayCurrency)
        let previousSpendMinor = previousWindowSpend(start: period.start, elapsedEnd: elapsedEnd, converter: converter)
        computeAnalytics(
            converter: converter,
            totals: totals,
            filtered: filtered,
            startDate: period.start,
            elapsedEnd: elapsedEnd,
            previousSpendMinor: previousSpendMinor
        )
        isLoading = false
    }

    /// Spend (the shared rule) of the window as long as [start, elapsedEnd) just before
    /// it; nil when the period has no meaningful baseline.
    private func previousWindowSpend(start: Date, elapsedEnd: Date, converter: CurrencyConverter) -> Int64? {
        guard selectedPeriod != .allTime else { return nil }
        let length = elapsedEnd.timeIntervalSince(start)
        let previous = facade.getPeriodTotals(period: SpendingPeriod(
            startEpochMillis: start.addingTimeInterval(-length).epochMillis,
            endEpochMillis: start.epochMillis
        ))
        guard !previous.spendRows.isEmpty else { return nil }
        return converter.totalsOf(period: previous).spent.amountMinor
    }

    /// A split row shows as its part in this category, the amount the category's figure counts.
    func transactions(inCategory category: String) -> [SharedRecentTransactionItem] {
        PeriodSpending.shared.categoryRows(rows: periodTransactions)
            .filter { ($0.category.isEmpty ? "Others" : $0.category) == category }
    }

    func transactions(forMerchant merchant: String) -> [SharedRecentTransactionItem] {
        periodTransactions.filter { $0.merchantName == merchant }
    }

    func selectPeriod(_ period: AnalyticsPeriod) {
        selectedPeriod = period
        loadAnalytics()
    }

    func selectTypeFilter(_ filter: AnalyticsTypeFilter) {
        selectedTypeFilter = filter
        loadAnalytics()
    }

    /// Distinct slice colours, by rank (category colours collide: three greens).
    /// One per pie slice; the rest share the grey of the pie's "Others" slice.
    private static let slicePalette: [Color] = [.blue, .orange, .green, .pink, .purple, .teal, .yellow]

    /// `txn`'s figure in each category it counts in: the whole of `convertedMinor` in its own
    /// category, or, when it's split, `convertedMinor` shared out in proportion to the parts.
    /// The shares are cut at running totals, so they always add up to `convertedMinor` exactly:
    /// converting each part on its own could round the slices a minor unit away from the row.
    nonisolated static func categoryShares(of txn: SharedRecentTransactionItem, convertedMinor: Int64) -> [(String, Int64)] {
        let name = { (category: String) in category.isEmpty ? "Others" : category }
        let total = txn.amountMinor
        // Stored splits always add up to the row (TransactionSplits); anything else counts as unsplit.
        var sum: Int64 = 0
        for part in txn.splits {
            guard part.amountMinor > 0 else { return [(name(txn.category), convertedMinor)] }
            let (next, overflow) = sum.addingReportingOverflow(part.amountMinor)
            guard !overflow else { return [(name(txn.category), convertedMinor)] }
            sum = next
        }
        guard !txn.splits.isEmpty, total > 0, sum == total else { return [(name(txn.category), convertedMinor)] }

        var shares: [(String, Int64)] = []
        var runningParts: Int64 = 0
        var allocated: Int64 = 0
        for part in txn.splits {
            runningParts += part.amountMinor
            // convertedMinor × runningParts ÷ total, in 128 bits; at most |convertedMinor| since runningParts ≤ total.
            let upTo = total.dividingFullWidth(convertedMinor.multipliedFullWidth(by: runningParts)).quotient
            shares.append((name(part.category), upTo - allocated))
            allocated = upTo
        }
        return shares
    }

    private func computeAnalytics(
        converter: CurrencyConverter,
        totals: PeriodTotals,
        filtered transactions: [SharedRecentTransactionItem],
        startDate: Date,
        elapsedEnd: Date,
        previousSpendMinor: Int64?
    ) {
        // Summary is the shared rule whatever the chip, the figures Home shows for
        // the same period. Totals are converted per transaction, like the charts.
        let converted = converter.totalsOf(period: totals)
        let spend = converted.spent
        let income = converted.income
        let net = converted.net
        let count = transactions.count

        // The average and the comparison use the spend of the days so far only, so an
        // entry dated later this month doesn't inflate them (it still counts in the total).
        let elapsed = SpendingPeriod(startEpochMillis: startDate.epochMillis, endEpochMillis: elapsedEnd.epochMillis)
        let elapsedSpendMinor = converter.totalsOf(
            period: PeriodSpending.shared.totals(rows: totals.rows, period: elapsed)
        ).spent.amountMinor
        let calendar = Calendar.current
        let daysBetween = max(1, calendar.dateComponents([.day], from: startDate, to: elapsedEnd).day ?? 1)
        // Signed like the spend it averages: days of refunds alone average below zero.
        let dailyAvg = elapsedSpendMinor / Int64(daysBetween)

        let trendPct: Int? = previousSpendMinor.flatMap { prev in
            guard prev > 0 else { return nil }
            return Int((Double(elapsedSpendMinor - prev) / Double(prev) * 100.0).rounded())
        }

        // Charts plot one currency: each amount converted to the display
        // currency. Amounts with no stored rate are left out of the charts
        // (they still show as their own lines on the summary).
        // Signed: a refund takes its amount off its category, day and merchant.
        let filter = selectedTypeFilter
        let charted: [(txn: SharedRecentTransactionItem, minor: Int64)] = transactions.compactMap { txn in
            guard let signed = filter.signedMinor(txn) else { return nil }
            return converter.convert(amountMinor: signed, currency: txn.currency).map { (txn, $0.int64Value) }
        }

        // Category breakdown (follows the chip selection). A split row counts each part in its
        // own category, shared out of the row's one converted amount, so the slices add up to
        // the same figure as the summary and the trends.
        var categoryTotals: [String: (total: Int64, count: Int)] = [:]
        for (txn, minor) in charted {
            for (cat, share) in Self.categoryShares(of: txn, convertedMinor: minor) {
                let existing = categoryTotals[cat] ?? (total: 0, count: 0)
                categoryTotals[cat] = (total: existing.total + share, count: existing.count + 1)
            }
        }

        // Shares are of the categories above zero only: a refund-heavy category can't
        // shrink the whole, or make it zero or negative.
        let positiveTotal = categoryTotals.values.reduce(Int64(0)) { $0 + max($1.total, 0) }
        let sortedCategories = categoryTotals.sorted { $0.value.total > $1.value.total }
        categoryBreakdown = sortedCategories.enumerated().map { index, entry in
            CategoryBreakdownItem(
                name: entry.key,
                totalMinor: entry.value.total,
                count: entry.value.count,
                percentage: entry.value.total > 0 && positiveTotal > 0
                    ? Double(entry.value.total) / Double(positiveTotal) * 100.0 : 0,
                color: index < Self.slicePalette.count ? Self.slicePalette[index] : .gray
            )
        }

        let topCategory = sortedCategories.first { $0.value.total > 0 }
        summary = AnalyticsSummaryData(
            totalSpending: spend,
            income: income,
            net: net,
            transactionCount: count,
            periodHasRows: !totals.rows.isEmpty,
            dailyAverageMinor: dailyAvg,
            topCategoryName: topCategory?.key,
            topCategoryIcon: nil,
            spendingTrendPct: trendPct
        )

        // Spending trends: daily for a month, weekly for 3 months, monthly
        // beyond. Long ranges start at the first bucket with data, not at an
        // empty stretch months before it.
        let bucket = selectedPeriod.chartBucket
        chartBucket = bucket
        func bucketStart(_ date: Date) -> Date {
            calendar.dateInterval(of: bucket, for: date)?.start ?? calendar.startOfDay(for: date)
        }
        var bucketTotals: [Date: Int64] = [:]
        for (txn, minor) in charted {
            bucketTotals[bucketStart(Date(epochMillis: txn.occurredAtEpochMillis)), default: 0] += minor
        }

        let rangeStart = bucketStart(startDate)
        let effectiveStart = bucket == .day ? rangeStart : (bucketTotals.keys.min() ?? rangeStart)
        // elapsedEnd is never counted, so the last bucket holds the instant just before it.
        // A row dated later in the period (a planned entry) is in the totals, so the chart
        // runs on to its bucket instead of dropping it.
        let todayBucket = bucketStart(min(elapsedEnd.addingTimeInterval(-1), Date()))
        let effectiveEnd = max(todayBucket, bucketTotals.keys.max() ?? todayBucket)
        var current = effectiveStart
        var dailyItems: [DailySpendingItem] = []
        while current <= effectiveEnd {
            dailyItems.append(DailySpendingItem(
                date: current,
                totalMinor: bucketTotals[current] ?? 0
            ))
            guard let next = calendar.date(byAdding: bucket, value: 1, to: current) else { break }
            // Back to the bucket's start: a range that starts at a skipped midnight (01:00)
            // would otherwise key every later day at 01:00 and miss the rows keyed at 00:00.
            current = bucketStart(next)
        }
        // No rows under the chip: no chart of empty bars under the summary.
        dailySpending = charted.isEmpty ? [] : dailyItems

        // Merchant ranking
        var merchantTotals: [String: (total: Int64, count: Int)] = [:]
        for (txn, minor) in charted {
            let merchant = txn.merchantName
            let existing = merchantTotals[merchant] ?? (total: 0, count: 0)
            merchantTotals[merchant] = (total: existing.total + minor, count: existing.count + 1)
        }

        merchantRanking = merchantTotals
            .sorted { $0.value.total > $1.value.total }
            .prefix(10)
            .map { MerchantRankingItem(name: $0.key, totalMinor: $0.value.total, count: $0.value.count) }
    }
}
