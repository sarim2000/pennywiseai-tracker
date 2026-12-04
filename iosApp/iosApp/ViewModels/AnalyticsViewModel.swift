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
        case .income: return rule.incomeMinor(row: row)?.int64Value
        }
    }

    func includes(_ row: SharedRecentTransactionItem) -> Bool {
        signedMinor(row) != nil
    }
}

enum AnalyticsGrouping: String, CaseIterable, Identifiable {
    case category = "Category"
    case merchant = "Merchant"
    case account = "Account"
    case tag = "Tag"
    case weekday = "Weekday"

    var id: Self { self }

    /// Every breakdown uses the same signed amount as the selected chart filter. Keep
    /// original currencies so a group stays complete even with no exchange rate.
    func breakdown(
        rows: [SharedRecentTransactionItem],
        filter: AnalyticsTypeFilter,
        tagsByTransaction: [Int64: [String]] = [:],
        categoryParents: [String: String] = [:],
        calendar: Calendar = .current
    ) -> [AnalyticsGroup] {
        enum Key: Hashable {
            case named(String)
            case account(String, String?)
            case tag(AnalyticsTagBucket)
            case weekday(Int)
            case unassigned
        }

        func keys(for row: SharedRecentTransactionItem) -> [Key] {
            switch self {
            case .category:
                let category = row.category.isEmpty ? String(localized: "Others") : row.category
                return [.named(categoryParents[category] ?? category)]
            case .merchant: return [.named(row.merchantName)]
            case .account:
                guard let bank = row.bankName, !bank.isEmpty else { return [.unassigned] }
                return [.account(bank, row.accountLast4)]
            case .tag:
                return AnalyticsTagBucket.buckets(for: tagsByTransaction[row.transactionId]).map(Key.tag)
            case .weekday:
                return [.weekday(calendar.component(.weekday, from: Date(epochMillis: row.occurredAtEpochMillis)))]
            }
        }

        let matching = rows.filter(filter.includes)
        let groupedRows = self == .category ? PeriodSpending.shared.categoryRows(rows: matching) : matching
        var byKey: [Key: [SharedRecentTransactionItem]] = [:]
        for row in groupedRows {
            for key in keys(for: row) {
                byKey[key, default: []].append(row)
            }
        }

        return byKey.map { key, rows in
            let title: String
            let keyDescription: String
            switch key {
            case .named(let value):
                title = value
                keyDescription = "named-\(value)"
            case .account(let bank, let number):
                title = number.map { "\(bank) •\($0)" } ?? bank
                keyDescription = "account-\(bank.count)-\(bank)-\(number ?? "")"
            case .tag(let bucket):
                title = bucket.title
                keyDescription = bucket.groupID
            case .weekday(let day):
                title = calendar.standaloneWeekdaySymbols[day - 1]
                let index = (day - calendar.firstWeekday + 7) % 7
                keyDescription = "day-\(index)"
            case .unassigned:
                title = String(localized: "No account")
                keyDescription = "unassigned"
            }
            let byCurrency = Dictionary(grouping: rows, by: { $0.currency.uppercased() })
            let sums = byCurrency.mapValues { entries in
                entries.compactMap(filter.signedMinor).reduce(Decimal.zero) { $0 + Decimal($1) }
            }
            let totals = sums.compactMap { currency, sum in
                analyticsMinor(sum).map { CurrencyTotal(currency: currency, amountMinor: $0) }
            }.sorted { $0.currency < $1.currency }
            let unavailable = sums.keys.filter { currency in !totals.contains { $0.currency == currency } }.sorted()
            return AnalyticsGroup(id: keyDescription, title: title, totals: totals, transactions: rows, unavailableCurrencies: unavailable)
        }.sorted { lhs, rhs in
            if self == .weekday { return lhs.id < rhs.id }
            if lhs.transactions.count != rhs.transactions.count { return lhs.transactions.count > rhs.transactions.count }
            let order = lhs.title.localizedStandardCompare(rhs.title)
            return order == .orderedSame ? lhs.id < rhs.id : order == .orderedAscending
        }
    }
}

struct AnalyticsGroup: Identifiable {
    let id: String
    let title: String
    let totals: [CurrencyTotal]
    let transactions: [SharedRecentTransactionItem]
    let unavailableCurrencies: [String]
}

enum AnalyticsTagBucket: Hashable {
    case named(String)
    case untagged

    static func buckets(for tags: [String]?) -> Set<Self> {
        guard let tags, !tags.isEmpty else { return [.untagged] }
        return Set(tags.map(Self.named))
    }

    var title: String {
        switch self {
        case .named(let name): return name
        case .untagged: return String(localized: "Untagged")
        }
    }

    var groupID: String {
        switch self {
        case .named(let name): return "named-\(name)"
        case .untagged: return "unassigned"
        }
    }
}

typealias AnalyticsChartRow = (txn: SharedRecentTransactionItem, minor: Int64)

struct AnalyticsTagBreakdown {
    struct Group {
        let bucket: AnalyticsTagBucket
        let amount: Decimal
    }

    let currency: String
    let groups: [Group]
    let listHasOverlap: Bool
    let chartHasOverlap: Bool
    let hasUnconvertedRows: Bool
    private let chartedRows: [(transaction: SharedRecentTransactionItem, buckets: Set<AnalyticsTagBucket>)]

    var hasNegativeGroup: Bool { groups.contains { $0.amount < .zero } }
    var canShowDonut: Bool { !chartHasOverlap && !hasNegativeGroup && groups.contains { $0.amount > .zero } }

    init(
        rows: [AnalyticsChartRow],
        tagsByTransaction: [Int64: [String]],
        currency: String,
        hasUnconvertedRows: Bool
    ) {
        self.currency = currency
        self.hasUnconvertedRows = hasUnconvertedRows
        listHasOverlap = tagsByTransaction.values.contains { Set($0).count > 1 }

        var amounts: [AnalyticsTagBucket: Decimal] = [:]
        var seen: Set<Int64> = []
        var charted: [(transaction: SharedRecentTransactionItem, buckets: Set<AnalyticsTagBucket>)] = []
        for (row, minor) in rows where seen.insert(row.transactionId).inserted {
            let buckets = AnalyticsTagBucket.buckets(for: tagsByTransaction[row.transactionId])
            charted.append((row, buckets))
            for bucket in buckets {
                amounts[bucket, default: .zero] += Decimal(minor)
            }
        }
        chartedRows = charted
        chartHasOverlap = charted.contains { $0.buckets.count > 1 }
        groups = amounts.map { Group(bucket: $0.key, amount: $0.value) }.sorted { lhs, rhs in
            if lhs.amount != rhs.amount { return lhs.amount > rhs.amount }
            return lhs.bucket.groupID < rhs.bucket.groupID
        }
    }

    func transactions(in buckets: Set<AnalyticsTagBucket>) -> [SharedRecentTransactionItem] {
        chartedRows.compactMap { $0.buckets.isDisjoint(with: buckets) ? nil : $0.transaction }
    }
}

private func analyticsMinor(_ value: Decimal) -> Int64? {
    guard value >= Decimal(Int64.min), value <= Decimal(Int64.max) else { return nil }
    return NSDecimalNumber(decimal: value).int64Value
}

enum AnalyticsReviewCycle: String, CaseIterable, Identifiable {
    case week = "Week"
    case month = "Month"
    case year = "Year"

    var id: Self { self }

    private var component: Calendar.Component {
        switch self {
        case .week: return .weekOfYear
        case .month: return .month
        case .year: return .year
        }
    }

    func interval(containing date: Date, calendar: Calendar = .current) -> DateInterval {
        calendar.dateInterval(of: component, for: date) ?? DateInterval(start: date, duration: 0)
    }

    func latestCompleted(on date: Date = Date(), calendar: Calendar = .current) -> DateInterval {
        let current = interval(containing: date, calendar: calendar)
        return interval(containing: current.start.addingTimeInterval(-1), calendar: calendar)
    }
}

struct AnalyticsReviewCurrency: Identifiable {
    var id: String { currency }
    let currency: String
    let spentMinor: Int64
    let incomeMinor: Int64
    let netMinor: Int64
    let previousSpendMinor: Int64?
    let transactions: [SharedRecentTransactionItem]

    var spendChangeMinor: Int64? {
        guard let previousSpendMinor else { return nil }
        let (difference, overflow) = spentMinor.subtractingReportingOverflow(previousSpendMinor)
        return overflow ? nil : difference
    }

    static func compare(current: PeriodTotals, previous: PeriodTotals) -> [Self] {
        func figures(_ totals: [CurrencyTotal]) -> [String: Int64] {
            totals.reduce(into: [:]) { result, total in result[total.currency] = total.amountMinor }
        }
        let spent = figures(current.spent)
        let income = figures(current.income)
        let net = figures(current.net)
        let earlier = figures(previous.spent)
        let rows = Dictionary(grouping: current.spendRows + current.incomeRows, by: \.currency)
        return Set(rows.keys).union(earlier.keys).sorted().map { currency in
            AnalyticsReviewCurrency(
                currency: currency,
                spentMinor: spent[currency] ?? 0,
                incomeMinor: income[currency] ?? 0,
                netMinor: net[currency] ?? 0,
                previousSpendMinor: earlier[currency],
                transactions: (rows[currency] ?? []).sorted { $0.occurredAtEpochMillis > $1.occurredAtEpochMillis }
            )
        }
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
    let date: Date
    let totalMinor: Int64
    let hasTransactions: Bool
    var id: Date { date }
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
    let dailyAverage: ConvertedTotal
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
    @Published private(set) var customPeriod: SpendingPeriod?
    @Published private(set) var selectedGrouping: AnalyticsGrouping = .category
    @Published private(set) var groupedTransactions: [AnalyticsGroup] = []
    @Published private(set) var tagBreakdown: AnalyticsTagBreakdown?
    @Published private(set) var originalSpent: [CurrencyTotal] = []
    @Published var isLoading = false

    @Published var summary: AnalyticsSummaryData?
    @Published var categoryBreakdown: [CategoryBreakdownItem] = []
    @Published var dailySpending: [DailySpendingItem] = []
    @Published var chartBucket: Calendar.Component = .day
    @Published var merchantRanking: [MerchantRankingItem] = []
    /// The period's transactions after the type-filter chip — kept so category
    /// and merchant rows can drill through to their underlying transactions.
    @Published var periodTransactions: [SharedRecentTransactionItem] = []
    private var categoryParents: [String: String] = [:]
    private var chartedRows: [AnalyticsChartRow] = []
    private var chartCurrency = ""
    private var chartTransactions: [SharedRecentTransactionItem] { chartedRows.map(\.txn) }

    var currentPeriod: SpendingPeriod { customPeriod ?? selectedPeriod.period }

    var currentPeriod: SpendingPeriod { customPeriod ?? selectedPeriod.period }

    func loadAnalytics() {
        isLoading = true
        let period = currentPeriod
        // The days so far: a running month's average and comparison count only those.
        let startOfTomorrow = Calendar.current.date(byAdding: .day, value: 1, to: Calendar.current.startOfDay(for: Date()))!
        let elapsedEnd = min(period.end, startOfTomorrow)

        // One fetch: the summary always needs both sides (income vs spend),
        // the lists then apply the chip in memory.
        let totals = facade.getPeriodTotals(period: period)
        categoryParents = CategoryHierarchy.shared.parents(categories: facade.getAllCategories())
        originalSpent = originalSpendingTotals(totals.spendRows)
        let filtered = totals.rows.filter { selectedTypeFilter.includes($0) }
        periodTransactions = filtered
        updateGroups()

        let converter = CurrencyManager.shared.converter(using: facade)
        let previousSpendMinor = previousWindowSpend(start: period.start, elapsedEnd: elapsedEnd, converter: converter)
        computeAnalytics(
            converter: converter,
            totals: totals,
            filtered: filtered,
            startDate: period.start,
            elapsedEnd: elapsedEnd,
            previousSpendMinor: previousSpendMinor
        )
        updateGroups()
        isLoading = false
    }

    /// Spend (the shared rule) of the window as long as [start, elapsedEnd) just before
    /// it; nil when the period has no meaningful baseline.
    private func previousWindowSpend(start: Date, elapsedEnd: Date, converter: CurrencyConverter) -> Int64? {
        guard customPeriod != nil || selectedPeriod != .allTime, start < elapsedEnd else { return nil }
        let length = elapsedEnd.timeIntervalSince(start)
        let previous = facade.getPeriodTotals(period: SpendingPeriod(
            startEpochMillis: start.addingTimeInterval(-length).epochMillis,
            endEpochMillis: start.epochMillis
        ))
        guard !previous.spendRows.isEmpty else { return nil }
        let spent = converter.totalsOf(period: previous).spent
        return spent.isTotalUnavailable || !spent.unconverted.isEmpty ? nil : spent.amountMinor
    }

    /// A split row shows as its part in this category, the amount the category's figure counts.
    func transactions(inCategory category: String) -> [SharedRecentTransactionItem] {
        PeriodSpending.shared.categoryRows(rows: periodTransactions)
            .filter { row in
                let name = row.category.isEmpty ? "Others" : row.category
                return name == category || categoryParents[name] == category
            }
    }

    func transactions(forMerchant merchant: String) -> [SharedRecentTransactionItem] {
        periodTransactions.filter { $0.merchantName == merchant }
    }

    func transactions(forChartBucket date: Date, calendar: Calendar = .current) -> [SharedRecentTransactionItem] {
        guard let interval = calendar.dateInterval(of: chartBucket, for: date) else { return [] }
        return chartTransactions.filter {
            let timestamp = Date(epochMillis: $0.occurredAtEpochMillis)
            return timestamp >= interval.start && timestamp < interval.end
        }
    }

    func transactions(forChartCategories categories: Set<String>) -> [SharedRecentTransactionItem] {
        PeriodSpending.shared.categoryRows(rows: chartTransactions).filter { row in
            let name = row.category.isEmpty ? "Others" : row.category
            return categories.contains(categoryParents[name] ?? name)
        }
    }

    func selectPeriod(_ period: AnalyticsPeriod) {
        customPeriod = nil
        selectedPeriod = period
        loadAnalytics()
    }

    func selectCustomPeriod(from start: Date, through end: Date) {
        customPeriod = .days(from: start, through: end)
        loadAnalytics()
    }

    func selectGrouping(_ grouping: AnalyticsGrouping) {
        selectedGrouping = grouping
        updateGroups()
    }

    func selectTypeFilter(_ filter: AnalyticsTypeFilter) {
        selectedTypeFilter = filter
        loadAnalytics()
    }

    private func updateGroups() {
        var tagsByTransaction: [Int64: [String]] = [:]
        if selectedGrouping == .tag {
            let periodIds = Set(periodTransactions.map(\.transactionId))
            for tag in facade.getTags() {
                for id in facade.getTransactionIdsWithTag(tagId: tag.id) {
                    let transactionId = id.int64Value
                    if periodIds.contains(transactionId) {
                        tagsByTransaction[transactionId, default: []].append(tag.name)
                    }
                }
            }
            tagBreakdown = AnalyticsTagBreakdown(
                rows: chartedRows,
                tagsByTransaction: tagsByTransaction,
                currency: chartCurrency,
                hasUnconvertedRows: chartedRows.count < periodTransactions.count
            )
        } else {
            tagBreakdown = nil
        }
        groupedTransactions = selectedGrouping.breakdown(
            rows: periodTransactions,
            filter: selectedTypeFilter,
            tagsByTransaction: tagsByTransaction,
            categoryParents: categoryParents
        )
    }

    /// Distinct slice colours, by rank (category colours collide: three greens).
    /// One per pie slice; the rest share the grey of the pie's "Others" slice.
    static let slicePalette: [Color] = [.blue, .orange, .green, .pink, .purple, .teal, .yellow]

    nonisolated static func chartRows(
        _ rows: [SharedRecentTransactionItem],
        filter: AnalyticsTypeFilter,
        convert: (Int64, String) -> Int64?
    ) -> [AnalyticsChartRow] {
        rows.compactMap { row in
            guard let signed = filter.signedMinor(row), let converted = convert(signed, row.currency) else { return nil }
            return (row, converted)
        }
    }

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
        let elapsedSpend = converter.totalsOf(
            period: PeriodSpending.shared.totals(rows: totals.rows, period: elapsed)
        ).spent
        let elapsedSpendMinor = elapsedSpend.amountMinor
        let calendar = Calendar.current
        let daysBetween = max(1, calendar.dateComponents([.day], from: startDate, to: elapsedEnd).day ?? 1)
        // Signed like the spend it averages: days of refunds alone average below zero.
        let dailyAvg = ConvertedTotal(
            currency: elapsedSpend.currency,
            amountMinor: elapsedSpendMinor / Int64(daysBetween),
            unconverted: elapsedSpend.unconverted.map {
                CurrencyTotal(currency: $0.currency, amountMinor: $0.amountMinor / Int64(daysBetween))
            },
            isTotalUnavailable: elapsedSpend.isTotalUnavailable
        )

        let trendPct: Int? = previousSpendMinor.flatMap { prev in
            guard prev > 0, !elapsedSpend.isTotalUnavailable, elapsedSpend.unconverted.isEmpty else { return nil }
            return Int(exactly: ((Double(elapsedSpendMinor) - Double(prev)) / Double(prev) * 100.0).rounded())
        }

        // Charts plot one currency: each amount converted to the display
        // currency. Amounts with no stored rate are left out of the charts
        // (they still show as their own lines on the summary).
        // Signed: a refund takes its amount off its category, day and merchant.
        let charted = Self.chartRows(transactions, filter: selectedTypeFilter) { minor, currency in
            converter.convert(amountMinor: minor, currency: currency)?.int64Value
        }
        chartedRows = charted
        chartCurrency = converter.baseCurrency

        // Category breakdown (follows the chip selection). A split row counts each part in its
        // own category, shared out of the row's one converted amount, so the slices add up to
        // the same figure as the summary and the trends.
        var categoryTotals: [String: (total: Decimal, count: Int)] = [:]
        for (txn, minor) in charted {
            var shares: [String: Decimal] = [:]
            for (category, share) in Self.categoryShares(of: txn, convertedMinor: minor) {
                shares[categoryParents[category] ?? category, default: .zero] += Decimal(share)
            }
            for (category, share) in shares {
                let existing = categoryTotals[category] ?? (total: 0, count: 0)
                categoryTotals[category] = (total: existing.total + share, count: existing.count + 1)
            }
        }

        // Shares are of the categories above zero only: a refund-heavy category can't
        // shrink the whole, or make it zero or negative.
        let positiveTotal = categoryTotals.values.reduce(Decimal.zero) { $0 + max($1.total, 0) }
        let sortedCategories = categoryTotals.sorted { $0.value.total > $1.value.total }
        categoryBreakdown = sortedCategories.enumerated().compactMap { index, entry in
            guard let total = analyticsMinor(entry.value.total) else { return nil }
            return CategoryBreakdownItem(
                name: entry.key,
                totalMinor: total,
                count: entry.value.count,
                percentage: entry.value.total > 0 && positiveTotal > 0
                    ? NSDecimalNumber(decimal: entry.value.total * 100 / positiveTotal).doubleValue : 0,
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
            dailyAverage: dailyAvg,
            topCategoryName: topCategory?.key,
            topCategoryIcon: nil,
            spendingTrendPct: trendPct
        )

        // Spending trends: daily for a month, weekly for 3 months, monthly
        // beyond. Long ranges start at the first bucket with data, not at an
        // empty stretch months before it.
        let bucket: Calendar.Component
        if let customPeriod {
            let days = calendar.dateComponents([.day], from: customPeriod.start, to: customPeriod.end).day ?? 0
            bucket = days <= 31 ? .day : days <= 120 ? .weekOfYear : .month
        } else {
            bucket = selectedPeriod.chartBucket
        }
        chartBucket = bucket
        func bucketStart(_ date: Date) -> Date {
            calendar.dateInterval(of: bucket, for: date)?.start ?? calendar.startOfDay(for: date)
        }
        var chartTotals: [Date: Decimal] = [:]
        for (txn, minor) in charted {
            chartTotals[bucketStart(Date(epochMillis: txn.occurredAtEpochMillis)), default: 0] += Decimal(minor)
        }
        let bucketTotals = chartTotals.compactMapValues(analyticsMinor)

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
                totalMinor: bucketTotals[current] ?? 0,
                hasTransactions: bucketTotals[current] != nil
            ))
            guard let next = calendar.date(byAdding: bucket, value: 1, to: current) else { break }
            // Back to the bucket's start: a range that starts at a skipped midnight (01:00)
            // would otherwise key every later day at 01:00 and miss the rows keyed at 00:00.
            current = bucketStart(next)
        }
        // No rows under the chip: no chart of empty bars under the summary.
        dailySpending = charted.isEmpty || bucketTotals.count != chartTotals.count ? [] : dailyItems

        // Merchant ranking
        var merchantTotals: [String: (total: Decimal, count: Int)] = [:]
        for (txn, minor) in charted {
            let merchant = txn.merchantName
            let existing = merchantTotals[merchant] ?? (total: 0, count: 0)
            merchantTotals[merchant] = (total: existing.total + Decimal(minor), count: existing.count + 1)
        }

        merchantRanking = merchantTotals
            .sorted { $0.value.total > $1.value.total }
            .compactMap { entry in
                analyticsMinor(entry.value.total).map { MerchantRankingItem(name: entry.key, totalMinor: $0, count: entry.value.count) }
            }
        merchantRanking = Array(merchantRanking.prefix(10))
    }
}
