import Foundation
import Shared

/// A trip as it's being typed. Its dates are optional and both days are included; they only
/// suggest transactions to add, so changing them never moves one in or out.
struct TripDraft {
    var name = ""
    var note = ""
    var hasDates = false
    var firstDay: Date
    var lastDay: Date
    var calendar: Calendar
    /// The stored days as loaded, so saving an edit that leaves them alone writes them back as is.
    private var stored: (first: Date, last: Date)?

    init(today: Date = Date(), calendar: Calendar = .current) {
        self.calendar = calendar
        firstDay = calendar.startOfDay(for: today)
        lastDay = firstDay
    }

    /// The trip's fields, ready to edit.
    init(trip: SharedTripItem, calendar: Calendar = .current) {
        self.init(calendar: calendar)
        name = trip.name
        note = trip.note ?? ""
        if let start = trip.startEpochMillis?.int64Value, let end = trip.endEpochMillis?.int64Value {
            hasDates = true
            firstDay = Date(epochMillis: start)
            lastDay = Date(epochMillis: end)
            stored = (firstDay, lastDay)
        }
    }

    var datesProblem: String? {
        guard hasDates, calendar.startOfDay(for: lastDay) < calendar.startOfDay(for: firstDay) else { return nil }
        return "The last day can't be before the first."
    }

    var canSave: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && datesProblem == nil
    }

    /// The first instants of the first and last days in the device calendar, or nil without dates.
    /// Untouched dates keep their stored instants.
    var days: (first: Int64, last: Int64)? {
        guard hasDates else { return nil }
        if let stored, stored.first == firstDay, stored.last == lastDay {
            return (stored.first.epochMillis, stored.last.epochMillis)
        }
        return (calendar.startOfDay(for: firstDay).epochMillis, calendar.startOfDay(for: lastDay).epochMillis)
    }

    /// A trip's days as a span to look for transactions in: from the start of its first day up to
    /// (not including) the start of the day after its last. Nil when it has no dates.
    static func period(of trip: SharedTripItem, calendar: Calendar = .current) -> SpendingPeriod? {
        guard let start = trip.startEpochMillis?.int64Value, let end = trip.endEpochMillis?.int64Value else { return nil }
        let first = calendar.startOfDay(for: Date(epochMillis: start))
        guard let after = calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: Date(epochMillis: end))),
              after > first else { return nil }
        return SpendingPeriod(startEpochMillis: first.epochMillis, endEpochMillis: after.epochMillis)
    }

    /// "12 – 15 Mar 2027", or the one day for a one-day trip. Nil when it has no dates.
    static func datesLabel(of trip: SharedTripItem, calendar: Calendar = .current, locale: Locale = .current) -> String? {
        guard let start = trip.startEpochMillis?.int64Value, let end = trip.endEpochMillis?.int64Value else { return nil }
        let formatter = DateIntervalFormatter()
        formatter.calendar = calendar
        formatter.locale = locale
        formatter.dateStyle = .medium
        formatter.timeStyle = .none
        let first = Date(epochMillis: start)
        let last = max(first, Date(epochMillis: end))
        return formatter.string(from: first, to: last)
    }
}

/// The transactions a trip's dates suggest, and which are ticked to add.
struct TripCandidates {
    let rows: [SharedRecentTransactionItem]
    private(set) var selected: Set<Int64>

    /// Spending, card spend and refunds start ticked; other income starts unticked.
    init(rows: [SharedRecentTransactionItem]) {
        self.rows = rows
        selected = Set(rows.filter { Trips.shared.suggested(row: $0) }.map(\.transactionId))
    }

    func isSelected(_ row: SharedRecentTransactionItem) -> Bool {
        selected.contains(row.transactionId)
    }

    mutating func toggle(_ row: SharedRecentTransactionItem) {
        if selected.contains(row.transactionId) {
            selected.remove(row.transactionId)
        } else {
            selected.insert(row.transactionId)
        }
    }

    /// The ticked rows' ids, newest first.
    var selectedIds: [Int64] {
        rows.map(\.transactionId).filter(selected.contains)
    }
}
