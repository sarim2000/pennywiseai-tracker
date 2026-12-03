import Foundation
import Shared

struct SpendingInsightQuery: Hashable, Sendable {
    var cycle: AnalyticsReviewCycle = .month
    var olderBy = 0
    var currency: String?
    var category: String?
    var account: SpendingInsightAccount?
}

struct SpendingInsightAccount: Hashable, Identifiable, Sendable {
    var id: Self { self }
    let bank: String
    let last4: String

    init?(_ row: SharedRecentTransactionItem) {
        guard let bank = row.bankName, !bank.isEmpty else { return nil }
        self.bank = bank
        last4 = row.accountLast4 ?? ""
    }

    var title: String { last4.isEmpty ? bank : "\(bank) ••\(last4)" }
}

struct SpendingInsight: Identifiable {
    enum Fact {
        case categorySpike(category: String, spent: Int64, usual: Int64, cycles: Int)
        case unusualExpense(merchant: String, category: String, spent: Int64, median: Int64)
        case savingsRate(income: Int64, saved: Int64, percent: Int)
    }

    struct Evidence {
        let row: SharedRecentTransactionItem
        let minor: Int64
        let isIncome: Bool
    }

    struct ID: Hashable {
        enum Kind: Hashable { case spike(String), expense(Int64), savings }
        let currency: String
        let kind: Kind
    }

    let id: ID
    let fact: Fact
    let current: [Evidence]
    let earlier: [Evidence]

    var currency: String { id.currency }
}

struct SpendingInsightReport {
    let period: DateInterval
    let insights: [SpendingInsight]
}

struct SpendingInsightLedger {
    let rows: [SharedRecentTransactionItem]
    let categoryParents: [String: String]
    let trackedPayments: [SharedSubscriptionItem]

    var currencies: [String] {
        Set(rows.map { $0.currency.uppercased() }).sorted()
    }

    var earliest: Int64? { rows.lazy.map(\.occurredAtEpochMillis).min() }

    var accounts: [SpendingInsightAccount] {
        Set(rows.compactMap(SpendingInsightAccount.init)).sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
    }

    var categories: [String] {
        let names = Set(rows.flatMap { row in [row.category] + row.splits.map(\.category) }).filter { !$0.isEmpty }
        return names.union(names.compactMap { categoryParents[$0] }).sorted {
            categoryTitle($0).localizedStandardCompare(categoryTitle($1)) == .orderedAscending
        }
    }

    func categoryTitle(_ category: String) -> String {
        categoryParents[category].map { "\($0) › \(category)" } ?? category
    }
}

/// Completed-window versions of Android InsightRules' category spike, large purchase and savings rules.
/// All arithmetic and thresholds use signed personal figures from PeriodSpending in one original currency.
enum SpendingInsights {
    static func evaluate(
        _ ledger: SpendingInsightLedger, query: SpendingInsightQuery, now: Date = .now, calendar: Calendar = .current
    ) -> SpendingInsightReport {
        let periods = windows(query: query, now: now, calendar: calendar)
        let current = periods[0]
        guard periods.allSatisfy({ $0.duration > 0 }) else { return SpendingInsightReport(period: current, insights: []) }

        let scoped = ledger.rows.filter { row in
            let currencyMatches = query.currency.map { row.currency.uppercased() == $0 } ?? true
            let accountMatches = query.account.map { SpendingInsightAccount(row) == $0 } ?? true
            return currencyMatches && accountMatches &&
                (periods[3].start.epochMillis..<current.end.epochMillis).contains(row.occurredAtEpochMillis) &&
                PeriodSpending.shared.counts(row: row)
        }
        let currencies = Dictionary(grouping: scoped) { $0.currency.uppercased() }
        let insights = currencies.keys.sorted().flatMap { currency in
            findings(
                currency: currency, rows: currencies[currency] ?? [], periods: periods, query: query,
                ledger: ledger, calendar: calendar
            )
        }
        return SpendingInsightReport(period: current, insights: insights)
    }

    static func windows(query: SpendingInsightQuery, now: Date, calendar: Calendar) -> [DateInterval] {
        var current = query.cycle.latestCompleted(on: now, calendar: calendar)
        for _ in 0..<max(0, query.olderBy) { current = preceding(current, cycle: query.cycle, calendar: calendar) }
        var periods = [current]
        for _ in 0..<3 { periods.append(preceding(periods[periods.count - 1], cycle: query.cycle, calendar: calendar)) }
        return periods
    }

    private static func preceding(_ period: DateInterval, cycle: AnalyticsReviewCycle, calendar: Calendar) -> DateInterval {
        cycle.interval(containing: period.start.addingTimeInterval(-1), calendar: calendar)
    }

    private struct Window {
        let originalSpends: [SpendingInsight.Evidence]
        let incomes: [SpendingInsight.Evidence]
        let group: [String: [SpendingInsight.Evidence]]
        let days: Int

        var active: Bool { !originalSpends.isEmpty || !incomes.isEmpty }
        var spends: Decimal { SpendingInsights.sum(originalSpends) }
    }

    private static func findings(
        currency: String, rows: [SharedRecentTransactionItem], periods: [DateInterval],
        query: SpendingInsightQuery, ledger: SpendingInsightLedger, calendar: Calendar
    ) -> [SpendingInsight] {
        let windows = periods.map { period -> Window in
            let start = period.start.epochMillis
            let end = period.end.epochMillis
            let selected = rows.filter { (start..<end).contains($0.occurredAtEpochMillis) }
            let amounts = selected.compactMap(spendingEvidence)
            let parts = PeriodSpending.shared.categoryRows(rows: selected).compactMap(spendingEvidence)
            let income = selected.compactMap { row -> SpendingInsight.Evidence? in
                guard let minor = PeriodSpending.shared.incomeMinor(row: row)?.int64Value else { return nil }
                return .init(row: row, minor: minor, isIncome: true)
            }
            let filtered = parts.filter { matches($0.row.category, query: query, parents: ledger.categoryParents) }
            let group = Dictionary(grouping: filtered) { groupName($0.row.category, query: query, parents: ledger.categoryParents) }
            return Window(
                originalSpends: amounts, incomes: income, group: group,
                days: calendar.dateComponents([.day], from: period.start, to: period.end).day ?? 0
            )
        }
        guard let current = windows.first, current.days > 0 else { return [] }
        let earlier = Array(windows.dropFirst().filter { $0.active && $0.days > 0 })
        var insights = spikes(currency: currency, current: current, earlier: earlier)
        insights += largeExpenses(currency: currency, current: current, earlier: earlier, query: query, ledger: ledger)
        if query.account == nil, query.category == nil, let savings = savings(currency: currency, window: current) {
            insights.append(savings)
        }
        return insights
    }

    private static func spikes(currency: String, current: Window, earlier: [Window]) -> [SpendingInsight] {
        guard earlier.count >= 2 else { return [] }
        let count = Decimal(earlier.count)
        func adjusted(_ rows: [SpendingInsight.Evidence], days: Int) -> Decimal {
            sum(rows) * Decimal(current.days) / Decimal(days)
        }
        let typicalCurrencySpend = earlier.reduce(Decimal.zero) {
            $0 + adjusted($1.originalSpends, days: $1.days)
        } / count
        let floor = max(0, typicalCurrencySpend) / 20
        let facts = current.group.compactMap { category, evidence -> (Decimal, SpendingInsight)? in
            guard !["others", "uncategorized", "uncategorised"].contains(category.lowercased()) else { return nil }
            let spent = sum(evidence)
            let usual = earlier.reduce(Decimal.zero) { total, window in
                total + adjusted(window.group[category] ?? [], days: window.days)
            } / count
            let increase = spent - usual
            guard usual > 0, spent >= usual * 3 / 2, increase >= floor,
                  let observed = minor(spent), let expected = minor(usual), expected > 0 else { return nil }
            let insight = SpendingInsight(
                id: .init(currency: currency, kind: .spike(category)),
                fact: .categorySpike(category: category, spent: observed, usual: expected, cycles: earlier.count),
                current: newestFirst(evidence),
                earlier: newestFirst(earlier.flatMap { $0.group[category] ?? [] })
            )
            return (increase, insight)
        }
        return facts.sorted {
            if $0.0 != $1.0 { return $0.0 > $1.0 }
            guard case let .spike(left) = $0.1.id.kind, case let .spike(right) = $1.1.id.kind else { return false }
            return left < right
        }.prefix(3).map(\.1)
    }

    private static func largeExpenses(
        currency: String, current: Window, earlier: [Window], query: SpendingInsightQuery, ledger: SpendingInsightLedger
    ) -> [SpendingInsight] {
        let subscriptions = Set(ledger.trackedPayments.filter {
            $0.currency.uppercased() == currency && MoneyTotals.shared.isActiveSubscription(state: $0.state)
        }.map { normalizedMerchant($0.merchantName) })
        func candidate(_ entry: SpendingInsight.Evidence) -> Bool {
            entry.minor > 0 && entry.row.splits.isEmpty && !subscriptions.contains(normalizedMerchant(entry.row.merchantName)) &&
                matches(entry.row.category, query: query, parents: ledger.categoryParents)
        }
        let baseline = Dictionary(grouping: earlier.flatMap(\.originalSpends).filter(candidate)) {
            groupName($0.row.category, query: query, parents: ledger.categoryParents)
        }
        let unusual = current.originalSpends.filter(candidate).compactMap { entry -> (Int64, SpendingInsight)? in
            let category = groupName(entry.row.category, query: query, parents: ledger.categoryParents)
            guard let examples = baseline[category], examples.count >= 5 else { return nil }
            let values = examples.map(\.minor).sorted()
            let middle = values.count / 2
            let typical = values.count.isMultiple(of: 2)
                ? (Decimal(values[middle - 1]) + Decimal(values[middle])) / 2 : Decimal(values[middle])
            guard Decimal(entry.minor) > typical * 3, let median = minor(typical) else { return nil }
            return (
                entry.minor,
                SpendingInsight(
                    id: .init(currency: currency, kind: .expense(entry.row.transactionId)),
                    fact: .unusualExpense(merchant: entry.row.merchantName, category: category, spent: entry.minor, median: median),
                    current: [entry], earlier: newestFirst(examples)
                )
            )
        }
        return unusual.sorted {
            if $0.0 != $1.0 { return $0.0 > $1.0 }
            return ($0.1.current.first?.row.transactionId ?? 0) < ($1.1.current.first?.row.transactionId ?? 0)
        }.prefix(3).map(\.1)
    }

    private static func savings(currency: String, window: Window) -> SpendingInsight? {
        let incoming = sum(window.incomes)
        guard incoming > 0, !window.originalSpends.isEmpty else { return nil }
        let saved = incoming - window.spends
        let rate = saved * 100 / incoming
        guard rate >= 20 || rate < 0, let income = minor(incoming), let net = minor(saved) else { return nil }
        let percent = minor(min(999, max(-999, rate))) ?? 0
        let fact = SpendingInsight.Fact.savingsRate(income: income, saved: net, percent: Int(percent))
        return SpendingInsight(
            id: .init(currency: currency, kind: .savings), fact: fact,
            current: newestFirst(window.incomes + window.originalSpends), earlier: []
        )
    }

    private static func spendingEvidence(_ row: SharedRecentTransactionItem) -> SpendingInsight.Evidence? {
        guard let value = PeriodSpending.shared.spendMinor(row: row, includeCardSpend: false)?.int64Value,
              value != Int64.min, value != 0 else { return nil }
        return .init(row: row, minor: value, isIncome: false)
    }

    private static func matches(_ category: String, query: SpendingInsightQuery, parents: [String: String]) -> Bool {
        guard let selected = query.category else { return true }
        return category == selected || parents[category] == selected
    }

    private static func groupName(_ category: String, query: SpendingInsightQuery, parents: [String: String]) -> String {
        if let selected = query.category { return selected }
        return parents[category] ?? (category.isEmpty ? "Others" : category)
    }

    private static func normalizedMerchant(_ merchant: String) -> String {
        merchant.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    private static func sum(_ evidence: [SpendingInsight.Evidence]) -> Decimal {
        evidence.reduce(Decimal.zero) { $0 + Decimal($1.minor) }
    }

    private static func minor(_ value: Decimal) -> Int64? {
        guard !value.isNaN, value > Decimal(Int64.min), value <= Decimal(Int64.max) else { return nil }
        var value = value
        var rounded = Decimal()
        NSDecimalRound(&rounded, &value, 0, .plain)
        guard rounded > Decimal(Int64.min), rounded <= Decimal(Int64.max) else { return nil }
        return NSDecimalNumber(decimal: rounded).int64Value
    }

    private static func newestFirst(_ entries: [SpendingInsight.Evidence]) -> [SpendingInsight.Evidence] {
        entries.sorted {
            if $0.row.occurredAtEpochMillis != $1.row.occurredAtEpochMillis {
                return $0.row.occurredAtEpochMillis > $1.row.occurredAtEpochMillis
            }
            if $0.row.transactionId != $1.row.transactionId { return $0.row.transactionId > $1.row.transactionId }
            return $0.row.category < $1.row.category
        }
    }
}
