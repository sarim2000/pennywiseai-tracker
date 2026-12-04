import Foundation
import Shared

/// The editor keeps the dates and the decision to auto-add eligible new spending.
///
/// A day is stored as midnight UTC of that date, not as an instant in this time zone: a trip is
/// what someone takes across time zones, and 12 March has to read 12 March on landing as well.
struct TripDraft {
    var name = ""
    var note = ""
    var hasDates = false
    var hasLastDay = true
    var automaticAssignment = false
    var firstDay: Date
    var lastDay: Date
    var calendar: Calendar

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
        automaticAssignment = trip.automaticAssignment
        if let start = trip.startEpochMillis?.int64Value {
            hasDates = true
            firstDay = Self.localDay(stored: start, calendar: calendar)
            hasLastDay = trip.endEpochMillis != nil
            lastDay = trip.endEpochMillis.map { Self.localDay(stored: $0.int64Value, calendar: calendar) } ?? firstDay
        }
    }

    var datesProblem: String? {
        guard hasDates, hasLastDay, calendar.startOfDay(for: lastDay) < calendar.startOfDay(for: firstDay) else { return nil }
        return String(localized: "The last day can't be before the first.")
    }

    var canSave: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && datesProblem == nil
    }

    /// The first and last days as stored (midnight UTC of each date), or nil without dates.
    var days: (first: Int64, last: Int64?)? {
        guard hasDates else { return nil }
        return (Self.stored(day: firstDay, calendar: calendar), hasLastDay ? Self.stored(day: lastDay, calendar: calendar) : nil)
    }

    /// A trip's days as a span to look for transactions in: from the start of its first day up to
    /// (not including) the start of the day after its last, in this time zone. Nil when it has no dates.
    static func period(of trip: SharedTripItem, calendar: Calendar = .current, today: Date = Date()) -> SpendingPeriod? {
        guard let start = trip.startEpochMillis?.int64Value else { return nil }
        let first = localDay(stored: start, calendar: calendar)
        let last = trip.endEpochMillis.map { localDay(stored: $0.int64Value, calendar: calendar) }
            ?? max(first, calendar.startOfDay(for: today))
        // Start of day again: where a clock change skips midnight, a day can start at 01:00, and
        // a day added to that would take in the first hour of the day after.
        guard let next = calendar.date(byAdding: .day, value: 1, to: last) else { return nil }
        let after = calendar.startOfDay(for: next)
        guard after > first else { return nil }
        return SpendingPeriod(startEpochMillis: first.epochMillis, endEpochMillis: after.epochMillis)
    }

    /// "12 – 15 Mar 2027", or the one day for a one-day trip. Nil when it has no dates.
    static func datesLabel(of trip: SharedTripItem, calendar: Calendar = .current, locale: Locale = .current) -> String? {
        guard let start = trip.startEpochMillis?.int64Value else { return nil }
        let first = localDay(stored: start, calendar: calendar)
        guard let end = trip.endEpochMillis?.int64Value else {
            return String(localized: "From \(first.formatted(date: .abbreviated, time: .omitted))")
        }
        let formatter = DateIntervalFormatter()
        formatter.calendar = calendar
        formatter.timeZone = calendar.timeZone
        formatter.locale = locale
        formatter.dateStyle = .medium
        formatter.timeStyle = .none
        let last = max(first, localDay(stored: end, calendar: calendar))
        return formatter.string(from: first, to: last)
    }

    static func isAutomaticActive(_ trip: SharedTripItem, today: Date = Date(), calendar: Calendar = .current) -> Bool {
        guard trip.automaticAssignment, let start = trip.startEpochMillis?.int64Value else { return false }
        let day = stored(day: today, calendar: calendar)
        return day >= start && (trip.endEpochMillis.map { day <= $0.int64Value } ?? true)
    }

    /// The date [day] falls on here, as midnight UTC of that date.
    static func stored(day: Date, calendar: Calendar) -> Int64 {
        let date = calendar.dateComponents([.era, .year, .month, .day], from: day)
        return (utc(calendar).date(from: date) ?? calendar.startOfDay(for: day)).epochMillis
    }

    /// The start of the stored date in this time zone.
    static func localDay(stored millis: Int64, calendar: Calendar) -> Date {
        let date = utc(calendar).dateComponents([.era, .year, .month, .day], from: Date(epochMillis: millis))
        return calendar.startOfDay(for: calendar.date(from: date) ?? Date(epochMillis: millis))
    }

    /// The same calendar (Gregorian, Buddhist…) in UTC, so a date's components carry over as they are.
    private static func utc(_ calendar: Calendar) -> Calendar {
        var utc = calendar
        utc.timeZone = TimeZone(identifier: "UTC") ?? TimeZone(secondsFromGMT: 0)!
        return utc
    }
}

/// The transactions a trip's dates suggest, and which are ticked to add.
struct TripCandidates {
    let rows: [SharedRecentTransactionItem]
    private(set) var selected: Set<Int64>

    /// Spending, card spend and refunds start ticked; other income starts unticked.
    init(rows: [SharedRecentTransactionItem], suggest: Bool = true, exclusions: Set<Int64> = []) {
        self.rows = rows
        selected = suggest
            ? Set(rows.filter { !exclusions.contains($0.transactionId) && Trips.shared.suggested(row: $0) }.map(\.transactionId))
            : []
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
