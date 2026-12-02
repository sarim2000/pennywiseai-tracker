import Foundation
import Shared

extension Date {
    init(epochMillis: Int64) {
        self.init(timeIntervalSince1970: TimeInterval(epochMillis) / 1000.0)
    }

    var epochMillis: Int64 {
        Int64((timeIntervalSince1970 * 1000.0).rounded())
    }

    func formatted(as format: String = "dd MMM yyyy, hh:mm a") -> String {
        let formatter = DateFormatter()
        formatter.dateFormat = format
        return formatter.string(from: self)
    }
}

extension SpendingPeriod {
    /// The month holding [date] in the device calendar, as [first instant, next month's first
    /// instant): the "this month" Home, Analytics and the chat all total.
    static func month(containing date: Date = Date(), calendar: Calendar = .current) -> SpendingPeriod {
        // Both ends from one interval: where a clock change skips midnight on the 1st, adding a
        // month to the start would land past the next month's real start and overlap it.
        guard let month = calendar.dateInterval(of: .month, for: date) else {
            let day = calendar.startOfDay(for: date)
            let next = calendar.date(byAdding: .day, value: 1, to: day) ?? date
            return SpendingPeriod(startEpochMillis: day.epochMillis, endEpochMillis: next.epochMillis)
        }
        return SpendingPeriod(startEpochMillis: month.start.epochMillis, endEpochMillis: month.end.epochMillis)
    }

    /// The days [first] through [last] in the device calendar, as [first's first instant, the
    /// instant the day after [last] starts): a row late on [last] is in, one at the next
    /// midnight is not. Each day is the calendar's own, so a day a clock change shortens or
    /// lengthens is still exactly one day.
    static func days(from first: Date, through last: Date, calendar: Calendar = .current) -> SpendingPeriod {
        let start = calendar.dateInterval(of: .day, for: first)?.start ?? calendar.startOfDay(for: first)
        let lastDay = calendar.dateInterval(of: .day, for: max(first, last))
        let end = lastDay?.end ?? calendar.date(byAdding: .day, value: 1, to: start) ?? start
        return SpendingPeriod(startEpochMillis: start.epochMillis, endEpochMillis: end.epochMillis)
    }

    /// The device-calendar day holding [date].
    static func day(containing date: Date, calendar: Calendar = .current) -> SpendingPeriod {
        days(from: date, through: date, calendar: calendar)
    }

    var start: Date { Date(epochMillis: startEpochMillis) }
    var end: Date { Date(epochMillis: endEpochMillis) }
}
