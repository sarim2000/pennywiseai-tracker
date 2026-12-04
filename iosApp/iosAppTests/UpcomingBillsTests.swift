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
        for sub in facade.getSubscriptionSchedules() where sub.merchantName.hasPrefix(merchantPrefix) {
            _ = facade.deleteSubscription(id: sub.id)
        }
        for row in facade.getAllTransactions() where row.merchantName.hasPrefix(merchantPrefix) {
            _ = facade.deleteTransaction(transactionId: row.transactionId)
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
            nextPaymentEpochMillis: KotlinLong(value: due.epochMillis),
            billingCadence: nil, automaticallyMatch: false, direction: "EXPENSE"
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
            nextPaymentEpochMillis: nil, billingCadence: nil, automaticallyMatch: false,
            expectedUpdatedAtEpochMillis: nil, direction: nil
        ))
        let cleared = facade.getAllSubscriptions().first { $0.id == created.id }!
        XCTAssertNil(cleared.nextPaymentEpochMillis)
    }

    func testReminderDatesOnlyIncludeFutureActiveBills() {
        let cal = calendar("America/New_York")
        let today = cal.date(from: DateComponents(year: 2026, month: 3, day: 7, hour: 12))!
        let tomorrow = cal.date(byAdding: .day, value: 1, to: today)!
        let due = cal.startOfDay(for: tomorrow)
        func sub(_ id: Int64, state: String, due: Date?, direction: String = "EXPENSE") -> SharedSubscriptionItem {
            SharedSubscriptionItem(
                id: id, merchantName: "\(merchantPrefix)Reminder", amountMinor: 100, category: nil,
                currency: "USD", state: state, nextPaymentEpochMillis: due.map { KotlinLong(value: $0.epochMillis) },
                createdAtEpochMillis: 0, billingCadence: nil, billingAnchorDay: nil,
                automaticallyMatch: false, lastPaidAtEpochMillis: nil, updatedAtEpochMillis: 0, direction: direction
            )
        }
        let dates = SubscriptionReminders.dueDates(
            subscriptions: [
                sub(1, state: "ACTIVE", due: cal.startOfDay(for: today)),
                sub(2, state: "PAUSED", due: due),
                sub(3, state: "ACTIVE", due: due),
                sub(4, state: "ACTIVE", due: nil),
                sub(5, state: "ACTIVE", due: due, direction: "INCOME"),
            ],
            after: today,
            calendar: cal
        )
        XCTAssertEqual(dates.map(\.id), [3])
        XCTAssertEqual(dates.first?.date, cal.date(from: DateComponents(year: 2026, month: 3, day: 8, hour: 9)))
    }

    func testCompletingABillAdvancesOnceAndKeepsCurrency() async throws {
        let due = SpendingPeriod.day(containing: Date()).start
        let next = Calendar.current.date(byAdding: .month, value: 1, to: due)!
        let service = "\(merchantPrefix)Confirmed Bill"
        XCTAssertTrue(facade.createSubscription(
            merchantName: service, amountMinor: 1_225, category: nil, currency: "JOD",
            nextPaymentEpochMillis: KotlinLong(value: due.epochMillis),
            billingCadence: "MONTHLY", automaticallyMatch: false, direction: "EXPENSE"
        ))
        let bill = try XCTUnwrap(facade.getAllSubscriptions().first { $0.merchantName == service })
        let first = try await BillPayments.shared.complete(
            subscription: bill, nextDueEpochMillis: KotlinLong(value: next.epochMillis), logExpense: true
        )
        let retry = try await BillPayments.shared.complete(
            subscription: bill, nextDueEpochMillis: KotlinLong(value: next.epochMillis), logExpense: true
        )
        XCTAssertTrue(first.boolValue)
        XCTAssertFalse(retry.boolValue)
        let paid = facade.getAllTransactions().filter { $0.merchantName == service }
        XCTAssertEqual(paid.count, 1)
        XCTAssertEqual(paid.first?.currency, "JOD")
        XCTAssertEqual(paid.first?.amountMinor, 1_225)
        XCTAssertEqual(facade.getAllSubscriptions().first { $0.id == bill.id }?.nextPaymentEpochMillis?.int64Value, next.epochMillis)
    }

    func testTrackingIncomeLeavesTheLedgerAndBillsAlone() async throws {
        let due = Calendar.current.startOfDay(for: Date())
        let source = "\(merchantPrefix)Test Pay"
        XCTAssertTrue(facade.createSubscription(
            merchantName: source, amountMinor: 12_005, category: nil, currency: "JOD",
            nextPaymentEpochMillis: KotlinLong(value: due.epochMillis),
            billingCadence: "MONTHLY", automaticallyMatch: false, direction: "INCOME"
        ))
        let schedule = try XCTUnwrap(facade.getSubscriptionSchedules().first { $0.merchantName == source })
        XCTAssertEqual(schedule.direction, "INCOME")
        XCTAssertEqual(SubscriptionAutomation.shared.nextExpectedIncome(subscription: schedule)?.int64Value, due.epochMillis)
        XCTAssertFalse(facade.getAllSubscriptions().contains { $0.id == schedule.id })
        let paid = try await BillPayments.shared.forLedger(facade: facade).complete(
            subscription: schedule, nextDueEpochMillis: nil, logExpense: true
        )
        XCTAssertFalse(paid.boolValue)
        XCTAssertFalse(facade.getAllTransactions().contains { $0.merchantName == source })
    }
}
