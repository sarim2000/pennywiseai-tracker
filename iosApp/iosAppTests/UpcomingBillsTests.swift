import Shared
import XCTest
@testable import iosApp

/// Home's upcoming bills: the window, the due wording, and the next payment date a
/// subscription stores. Every name and amount here is made up.
final class UpcomingBillsTests: XCTestCase {
    private let facade = PennyWiseSharedFacade.companion.shared
    private let merchantPrefix = "P11 Test "

    private func calendar(_ zone: String) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: zone)!
        return calendar
    }

    private func bill(due: Date, overdue: Bool = false) -> UpcomingBill {
        UpcomingBill(
            subscriptionId: 1,
            merchantName: "\(merchantPrefix)Service",
            amountMinor: 1_000,
            currency: "USD",
            dueEpochMillis: due.epochMillis,
            isOverdue: overdue
        )
    }

    override func tearDown() {
        for sub in facade.getAllSubscriptions() where sub.merchantName.hasPrefix(merchantPrefix) {
            _ = facade.deleteSubscription(id: sub.id)
        }
        super.tearDown()
    }

    func testWindowStartsAtTodaysFirstInstantAndRunsThirtyDays() {
        let cal = calendar("Asia/Amman")
        let afternoon = cal.date(from: DateComponents(year: 2026, month: 2, day: 14, hour: 15))!
        let window = SpendingPeriod.days(30, from: afternoon, calendar: cal)
        XCTAssertEqual(window.start, cal.date(from: DateComponents(year: 2026, month: 2, day: 14)))
        XCTAssertEqual(window.end, cal.date(from: DateComponents(year: 2026, month: 3, day: 16)))
        XCTAssertFalse(window.contains(epochMillis: window.endEpochMillis))
    }

    func testWindowEndsAtMidnightAcrossAClockChange() {
        // Clocks in New York went forward on 8 March 2026: the window still ends at a midnight.
        let cal = calendar("America/New_York")
        let window = SpendingPeriod.days(30, from: cal.date(from: DateComponents(year: 2026, month: 3, day: 1, hour: 9))!, calendar: cal)
        XCTAssertEqual(window.end, cal.date(from: DateComponents(year: 2026, month: 3, day: 31)))
    }

    func testDueWords() {
        let cal = calendar("Asia/Amman")
        let now = cal.date(from: DateComponents(year: 2026, month: 2, day: 14, hour: 22))!
        let today = cal.startOfDay(for: now)
        let tomorrow = cal.date(byAdding: .day, value: 1, to: today)!
        let later = cal.date(byAdding: .day, value: 2, to: today)!
        let yesterday = cal.date(byAdding: .day, value: -1, to: today)!
        XCTAssertEqual(BillDue.of(bill(due: today), now: now, calendar: cal), .today)
        XCTAssertEqual(BillDue.of(bill(due: tomorrow), now: now, calendar: cal), .tomorrow)
        XCTAssertEqual(BillDue.of(bill(due: later), now: now, calendar: cal), .later)
        XCTAssertEqual(BillDue.of(bill(due: yesterday, overdue: true), now: now, calendar: cal), .overdue)
        XCTAssertEqual(BillDue.today.label(for: today), "Due today")
        XCTAssertTrue(BillDue.overdue.label(for: yesterday).hasPrefix("Overdue since "))
    }

    func testNextPaymentIsStoredAndCleared() {
        let due = Calendar.current.startOfDay(for: Date())
        XCTAssertTrue(facade.createSubscription(
            merchantName: "\(merchantPrefix)Streaming",
            amountMinor: 1_299,
            category: nil,
            currency: "USD",
            nextPaymentEpochMillis: KotlinLong(value: due.epochMillis)
        ))
        let created = facade.getAllSubscriptions().first { $0.merchantName == "\(merchantPrefix)Streaming" }!
        XCTAssertEqual(created.nextPaymentEpochMillis?.int64Value, due.epochMillis)

        // Due today: listed, not overdue.
        let upcoming = UpcomingBills.companion.from(subscriptions: [created], window: SpendingPeriod.days(30))
        XCTAssertEqual(upcoming.bills.map(\.isOverdue), [false])

        XCTAssertTrue(facade.updateSubscription(
            id: created.id,
            merchantName: created.merchantName,
            amountMinor: created.amountMinor,
            category: nil,
            currency: "USD",
            nextPaymentEpochMillis: nil
        ))
        let cleared = facade.getAllSubscriptions().first { $0.id == created.id }!
        XCTAssertNil(cleared.nextPaymentEpochMillis)
    }
}
