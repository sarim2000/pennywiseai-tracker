import Foundation
import Shared

/// Ledger spending in exact minor units, omitting a figure whose total can't be represented.
func originalSpendingTotals(_ spendRows: [SharedRecentTransactionItem]) -> [CurrencyTotal] {
    Dictionary(grouping: spendRows, by: \.currency).compactMap { currency, rows in
        let total = rows.reduce(Decimal.zero) { total, row in
            let minor = PeriodSpending.shared.spendMinor(row: row, includeCardSpend: false)?.int64Value ?? 0
            return total + Decimal(minor)
        }
        guard total >= Decimal(Int64.min), total <= Decimal(Int64.max) else { return nil }
        return CurrencyTotal(currency: currency, amountMinor: NSDecimalNumber(decimal: total).int64Value)
    }.sorted { $0.currency < $1.currency }
}

/// One day of the spending calendar: a whole device-calendar day, the same span the
/// transaction list's tap-through filters to.
struct SpendingCalendarDay: Identifiable, Equatable {
    let period: SpendingPeriod
    let dayOfMonth: Int
    /// Whether any row on the day counts toward spending (the shared rule: an expense or a
    /// refund). The cell shows only this marker, never a figure.
    let hasSpending: Bool

    var id: Int64 { period.startEpochMillis }
    var start: Date { period.start }
}

/// A month laid out for a seven-column grid that starts on the calendar's first weekday.
struct SpendingCalendarMonth {
    let period: SpendingPeriod
    /// Empty cells before the 1st, so it falls under its weekday.
    let leadingBlanks: Int
    let days: [SpendingCalendarDay]
    /// Every row dated in the month, counted or not (the list shows them all).
    let rows: [SharedRecentTransactionItem]
    private let spendingByDay: [Int64: [CurrencyTotal]]
    let heatmapCurrencies: [String]

    init(period: SpendingPeriod, rows: [SharedRecentTransactionItem], calendar: Calendar) {
        self.period = period
        let monthRows = rows.filter { period.contains(epochMillis: $0.occurredAtEpochMillis) }
        self.rows = monthRows
        let weekday = calendar.component(.weekday, from: period.start)
        leadingBlanks = (weekday - calendar.firstWeekday + 7) % 7

        let byDay = Dictionary(grouping: monthRows) {
            calendar.startOfDay(for: Date(epochMillis: $0.occurredAtEpochMillis)).epochMillis
        }.mapValues { PeriodSpending.shared.totals(rows: $0) }
        let spendDays = Set(byDay.compactMap { $0.value.spendRows.isEmpty ? nil : $0.key })
        spendingByDay = byDay.mapValues { originalSpendingTotals($0.spendRows) }
        heatmapCurrencies = Set(spendingByDay.values.flatMap { day in
            day.filter { $0.amountMinor > 0 }.map(\.currency)
        }).sorted()
        var days: [SpendingCalendarDay] = []
        var cursor = period.start
        while cursor < period.end {
            let day = SpendingPeriod.day(containing: cursor, calendar: calendar)
            // A day that doesn't move on would loop forever; no real calendar has one.
            guard day.end > cursor else { break }
            days.append(SpendingCalendarDay(
                period: day,
                dayOfMonth: calendar.component(.day, from: day.start),
                hasSpending: spendDays.contains(day.startEpochMillis)
            ))
            cursor = day.end
        }
        self.days = days
    }

    /// Positive net expenses within one currency, relative to that currency's busiest day.
    func heatmap(for currency: String) -> [Int64: Double] {
        let positive = spendingByDay.compactMapValues { day in
            day.first { $0.currency == currency && $0.amountMinor > 0 }?.amountMinor
        }
        guard let peak = positive.values.max() else { return [:] }
        return positive.mapValues { Double($0) / Double(peak) }
    }

    /// [day]'s spend, income and net by the shared rule, one figure per currency.
    func totals(on day: SpendingCalendarDay) -> PeriodTotals {
        PeriodSpending.shared.totals(rows: rows, period: day.period)
    }

    /// How many rows the list opens on for [day] (every row, as the list shows them).
    func rowCount(on day: SpendingCalendarDay) -> Int {
        rows.filter { day.period.contains(epochMillis: $0.occurredAtEpochMillis) }.count
    }

    /// The weekday initials in grid order, starting on the calendar's first weekday.
    static func weekdaySymbols(_ calendar: Calendar) -> [String] {
        let symbols = calendar.veryShortStandaloneWeekdaySymbols
        let first = calendar.firstWeekday - 1
        return Array(symbols[first...] + symbols[..<first])
    }
}

@MainActor
final class SpendingCalendarViewModel: ObservableObject {
    private let facade = PennyWiseSharedFacade.companion.shared
    private let calendar: Calendar

    /// Every row, read once per visit: paging months filters these instead of reading again.
    private var rows: [SharedRecentTransactionItem] = []
    @Published private(set) var month: SpendingCalendarMonth
    /// The selected day's start; nil until one is picked in a month other than this one.
    @Published var selectedDayStart: Int64?

    init(calendar: Calendar = .current) {
        self.calendar = calendar
        let now = Date()
        month = SpendingCalendarMonth(period: .month(containing: now, calendar: calendar), rows: [], calendar: calendar)
        selectedDayStart = SpendingPeriod.day(containing: now, calendar: calendar).startEpochMillis
    }

    var selectedDay: SpendingCalendarDay? {
        month.days.first { $0.id == selectedDayStart }
    }

    /// Whether the month shown is before this one; the calendar stops at today's month.
    var canShowNextMonth: Bool {
        month.period.end <= SpendingPeriod.month(containing: Date(), calendar: calendar).start
    }

    var isShowingThisMonth: Bool {
        month.period == SpendingPeriod.month(containing: Date(), calendar: calendar)
    }

    /// Reads the rows again (on appear, and on the way back from a day's transactions).
    func load() {
        rows = facade.getAllTransactions()
        month = SpendingCalendarMonth(period: month.period, rows: rows, calendar: calendar)
    }

    /// Moves a month back ([offset] -1) or forward (+1). Today is picked again in this month.
    func showMonth(offset: Int) {
        let target = offset < 0
            ? month.period.start.addingTimeInterval(-1)
            : month.period.end
        month = SpendingCalendarMonth(
            period: .month(containing: target, calendar: calendar),
            rows: rows,
            calendar: calendar
        )
        selectedDayStart = isShowingThisMonth
            ? SpendingPeriod.day(containing: Date(), calendar: calendar).startEpochMillis
            : nil
    }

    func select(_ day: SpendingCalendarDay) {
        selectedDayStart = day.id
    }
}
