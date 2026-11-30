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
        let start = calendar.dateInterval(of: .month, for: date)?.start ?? calendar.startOfDay(for: date)
        let end = calendar.date(byAdding: .month, value: 1, to: start) ?? date
        return SpendingPeriod(startEpochMillis: start.epochMillis, endEpochMillis: end.epochMillis)
    }

    var start: Date { Date(epochMillis: startEpochMillis) }
    var end: Date { Date(epochMillis: endEpochMillis) }
}
