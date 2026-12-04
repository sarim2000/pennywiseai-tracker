import Shared
import XCTest
@testable import iosApp

/// The spending calendar's month grid and day figures. Every merchant and amount here is made
/// up; nothing is written to the database.
final class SpendingCalendarTests: XCTestCase {
    private func calendar(_ zone: String, firstWeekday: Int = 1) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: zone)!
        calendar.firstWeekday = firstWeekday
        return calendar
    }

    private func row(
        _ type: String, _ minor: Int64, _ currency: String = "JOD", at date: Date,
        refund: Bool = false, excluded: Bool = false
    ) -> SharedRecentTransactionItem {
        SharedRecentTransactionItem(
            transactionId: 0, merchantName: "Calendar Test Shop", category: "Others", amountMinor: minor,
            currency: currency, transactionType: type, occurredAtEpochMillis: date.epochMillis, note: nil,
            bankName: nil, accountLast4: nil, isRefund: refund, excludedFromAnalytics: excluded, splits: [],
            transferPairId: nil, isTransferIn: false, reimbursementStatus: nil, billShareMinor: 0, billRepaymentMinor: 0
        )
    }

    private func month(_ cal: Calendar, _ year: Int, _ month: Int, rows: [SharedRecentTransactionItem] = []) -> SpendingCalendarMonth {
        let date = cal.date(from: DateComponents(year: year, month: month, day: 15))!
        return SpendingCalendarMonth(period: .month(containing: date, calendar: cal), rows: rows, calendar: cal)
    }

    func testTheFirstFallsUnderItsWeekdayFromTheCalendarsFirstWeekday() {
        // 1 March 2026 is a Sunday.
        XCTAssertEqual(month(calendar("Asia/Amman", firstWeekday: 1), 2026, 3).leadingBlanks, 0)
        XCTAssertEqual(month(calendar("Asia/Amman", firstWeekday: 2), 2026, 3).leadingBlanks, 6)
        XCTAssertEqual(month(calendar("Asia/Amman", firstWeekday: 7), 2026, 3).leadingBlanks, 1)
        XCTAssertEqual(SpendingCalendarMonth.weekdaySymbols(calendar("Asia/Amman", firstWeekday: 2)).count, 7)
        XCTAssertEqual(
            SpendingCalendarMonth.weekdaySymbols(calendar("Asia/Amman", firstWeekday: 2)).first,
            calendar("Asia/Amman").veryShortStandaloneWeekdaySymbols[1]
        )
    }

    func testEveryDayIsTheListsDayAndTheyTileTheMonth() {
        // March 2026 in Berlin has a 23-hour day (clocks go forward on the 29th).
        let cal = calendar("Europe/Berlin")
        let march = month(cal, 2026, 3)
        XCTAssertEqual(march.days.map(\.dayOfMonth), Array(1 ... 31))
        XCTAssertEqual(march.days.first?.period.startEpochMillis, march.period.startEpochMillis)
        XCTAssertEqual(march.days.last?.period.endEpochMillis, march.period.endEpochMillis)
        for (day, next) in zip(march.days, march.days.dropFirst()) {
            XCTAssertEqual(day.period.endEpochMillis, next.period.startEpochMillis)
        }
        for day in march.days {
            // The tap-through list filters with exactly this span.
            XCTAssertEqual(day.period, SpendingPeriod.days(from: day.start, through: day.start, calendar: cal))
        }
        let short = march.days[28]
        XCTAssertEqual(short.period.end.timeIntervalSince(short.period.start), 23 * 3_600)
    }

    func testAMarkerOnlyOnDaysWithSpending() {
        let cal = calendar("Asia/Amman")
        let on = { (day: Int, hour: Int) in cal.date(from: DateComponents(year: 2026, month: 3, day: day, hour: hour))! }
        let rows = [
            row("EXPENSE", 5_250, at: on(2, 23)),
            row("INCOME", 90_000, at: on(3, 9)),
            row("TRANSFER", 10_000, at: on(4, 9)),
            row("EXPENSE", 1_000, at: on(5, 9), excluded: true),
            row("INCOME", 2_000, at: on(6, 9), refund: true),
            // The next month's first instant is not this month's.
            row("EXPENSE", 1_000, at: cal.date(from: DateComponents(year: 2026, month: 4, day: 1))!),
        ]
        let march = month(cal, 2026, 3, rows: rows)
        let marked = march.days.filter(\.hasSpending).map(\.dayOfMonth)
        // Income, a transfer and an excluded row count as no spending; a refund comes off it.
        XCTAssertEqual(marked, [2, 6])
        XCTAssertEqual(march.rows.count, 5)
    }

    func testADaysSpendIsOneFigurePerCurrency() {
        let cal = calendar("Asia/Amman")
        let tenth = { (hour: Int) in cal.date(from: DateComponents(year: 2026, month: 3, day: 10, hour: hour))! }
        let rows = [
            row("EXPENSE", 10_005, "JOD", at: tenth(8)),
            row("EXPENSE", 2_500, "USD", at: tenth(12)),
            row("EXPENSE", 1_000, "JOD", at: tenth(23)),
            row("INCOME", 500, "JOD", at: tenth(13), refund: true),
            row("INCOME", 40_000, "JOD", at: tenth(9)),
            row("EXPENSE", 7_000, "JOD", at: cal.date(from: DateComponents(year: 2026, month: 3, day: 11))!),
        ]
        let march = month(cal, 2026, 3, rows: rows)
        let day = march.days[9]
        let spent = march.totals(on: day).spent
        // Never added across currencies; the refund comes off the JOD spend, income isn't spend.
        XCTAssertEqual(spent.map(\.currency), ["JOD", "USD"])
        XCTAssertEqual(spent.first { $0.currency == "JOD" }?.amountMinor, 10_505)
        XCTAssertEqual(spent.first { $0.currency == "USD" }?.amountMinor, 2_500)
        XCTAssertEqual(march.rowCount(on: day), 5)
        // The day is the same spend PeriodSpending gives for that span.
        XCTAssertEqual(spent, PeriodSpending.shared.totals(rows: rows, period: day.period).spent)
    }

    func testHeatmapScalesOnlyWithinOneCurrencyAndSkipsRefundOnlyDays() {
        let cal = calendar("Asia/Amman")
        func at(_ day: Int) -> Date {
            cal.date(from: DateComponents(year: 2026, month: 3, day: day))!
        }
        let march = month(cal, 2026, 3, rows: [
            row("EXPENSE", 200, at: at(2)),
            row("EXPENSE", 110, at: at(3)),
            row("INCOME", 10, at: at(3), refund: true),
            row("EXPENSE", 1_000, "USD", at: at(3)),
            row("INCOME", 30, at: at(4), refund: true)
        ])
        XCTAssertEqual(march.heatmapCurrencies, ["JOD", "USD"])
        XCTAssertEqual(march.heatmap(for: "JOD"), [at(2).epochMillis: 1, at(3).epochMillis: 0.5])
        XCTAssertEqual(march.heatmap(for: "USD"), [at(3).epochMillis: 1])
    }

    func testNativeCurrencyTotalDoesNotWrap() {
        let date = Date(timeIntervalSince1970: 1_800_000_000)
        let rows = [row("EXPENSE", .max, at: date), row("EXPENSE", 10, at: date),
                    row("EXPENSE", 25, "USD", at: date)]
        let totals = originalSpendingTotals(rows)
        XCTAssertEqual(totals.map(\.currency), ["USD"])
        XCTAssertEqual(totals.first?.amountMinor, 25)
    }

    func testChallengeUsesTheStartingZoneAndOneDayGrace() throws {
        let zone = try XCTUnwrap(TimeZone(identifier: "America/New_York"))
        let cal = calendar(zone.identifier)
        func at(_ day: Int) -> Date {
            cal.date(from: DateComponents(year: 2026, month: 3, day: day, hour: 12))!
        }
        let run = SpendingChallenge(kind: .noSpendDays, now: at(6), timeZone: zone)
        let expenses = [
            row("CREDIT", 10, "USD", at: at(7)),
            row("TRANSFER", 20, at: at(8)),
            row("EXPENSE", 30, at: at(9), excluded: true),
        ]
        let partial = run.score(rows: expenses, category: nil, now: at(8))
        XCTAssertEqual(partial.map(\.status), [.clean, .spent, .pending, .future, .future, .future, .future])
        let completed = run.score(rows: expenses, category: nil, now: at(14))
        var archive = SpendingChallengeArchive(active: run)
        archive.finish(run, days: completed, now: at(13))
        XCTAssertEqual(archive.active, run)
        archive.finish(run, days: completed, now: at(14))
        XCTAssertNil(archive.active)
        XCTAssertEqual(archive.history.first?.cleanDays, 6)
        XCTAssertEqual(archive.history.first?.won, true)
    }
}
