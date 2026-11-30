import Shared
import XCTest
@testable import iosApp

/// A trip as it's typed, and the days it suggests transactions from. Every value is made up.
final class TripDraftTests: XCTestCase {
    private var calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Amman")!
        return calendar
    }()

    private func day(_ y: Int, _ m: Int, _ d: Int, hour: Int = 0) -> Date {
        calendar.date(from: DateComponents(year: y, month: m, day: d, hour: hour))!
    }

    private func trip(start: Date?, end: Date?) -> SharedTripItem {
        SharedTripItem(
            id: 1, uid: "trip-1", name: "Test Trip", note: nil,
            startEpochMillis: start.map { KotlinLong(value: $0.epochMillis) },
            endEpochMillis: end.map { KotlinLong(value: $0.epochMillis) },
            transactionCount: 0, spent: []
        )
    }

    private func row(_ id: Int64, type: String = "EXPENSE", refund: Bool = false) -> SharedRecentTransactionItem {
        SharedRecentTransactionItem(
            transactionId: id, merchantName: "Test Shop", category: "Travel", amountMinor: 10_005, currency: "JOD",
            transactionType: type, occurredAtEpochMillis: 0, note: nil, bankName: nil, accountLast4: nil,
            isRefund: refund, excludedFromAnalytics: false, splits: [], transferPairId: nil, isTransferIn: false
        )
    }

    func testANameIsNeededAndDatesAreOptional() {
        var draft = TripDraft(today: day(2027, 3, 12, hour: 15), calendar: calendar)
        XCTAssertFalse(draft.canSave)
        draft.name = "  "
        XCTAssertFalse(draft.canSave)
        draft.name = "Test Trip"
        XCTAssertTrue(draft.canSave)
        XCTAssertNil(draft.days)
    }

    func testTheDaysAreStoredAsTheirFirstInstantsAndTheLastCantComeFirst() {
        var draft = TripDraft(today: day(2027, 3, 12), calendar: calendar)
        draft.name = "Test Trip"
        draft.hasDates = true
        draft.firstDay = day(2027, 3, 12, hour: 15)
        draft.lastDay = day(2027, 3, 15, hour: 9)
        XCTAssertEqual(draft.days?.first, day(2027, 3, 12).epochMillis)
        XCTAssertEqual(draft.days?.last, day(2027, 3, 15).epochMillis)

        // A one-day trip is fine; a last day before the first isn't.
        draft.lastDay = day(2027, 3, 12, hour: 1)
        XCTAssertTrue(draft.canSave)
        draft.lastDay = day(2027, 3, 11, hour: 23)
        XCTAssertEqual(draft.datesProblem, "The last day can't be before the first.")
        XCTAssertFalse(draft.canSave)
    }

    func testEditingKeepsTheStoredDaysUntilTheyChange() {
        let stored = trip(start: day(2027, 3, 12), end: day(2027, 3, 15))
        var draft = TripDraft(trip: stored, calendar: calendar)
        XCTAssertTrue(draft.hasDates)
        XCTAssertEqual(draft.days?.first, stored.startEpochMillis?.int64Value)
        draft.hasDates = false
        XCTAssertNil(draft.days)
    }

    func testBothDaysAreInTheSpanAndTheDayAfterIsNot() throws {
        let period = try XCTUnwrap(TripDraft.period(of: trip(start: day(2027, 3, 12), end: day(2027, 3, 15)), calendar: calendar))
        XCTAssertTrue(period.contains(epochMillis: day(2027, 3, 12).epochMillis))
        XCTAssertTrue(period.contains(epochMillis: day(2027, 3, 15, hour: 23).epochMillis))
        XCTAssertFalse(period.contains(epochMillis: day(2027, 3, 16).epochMillis))
        XCTAssertFalse(period.contains(epochMillis: day(2027, 3, 11, hour: 23).epochMillis))
        XCTAssertNil(TripDraft.period(of: trip(start: nil, end: nil), calendar: calendar))
    }

    func testSpendingAndRefundsStartTickedAndOtherIncomeDoesnt() {
        var candidates = TripCandidates(rows: [row(3), row(2, type: "INCOME"), row(1, type: "INCOME", refund: true)])
        XCTAssertEqual(candidates.selectedIds, [3, 1])
        candidates.toggle(row(2, type: "INCOME"))
        candidates.toggle(row(3))
        XCTAssertEqual(candidates.selectedIds, [2, 1])
    }

    func testATripInTwoCurrenciesListsBothFiguresNeverASum() {
        let item = SharedTripItem(
            id: 1, uid: "trip-1", name: "Test Trip", note: nil, startEpochMillis: nil, endEpochMillis: nil,
            transactionCount: 3,
            spent: [CurrencyTotal(currency: "JOD", amountMinor: 30_005), CurrencyTotal(currency: "USD", amountMinor: 2_500)]
        )
        let label = TripLabels.spent(item, hidden: false)
        XCTAssertTrue(label.contains(AmountFormatter.format(minorUnits: 30_005, currency: "JOD")), label)
        XCTAssertTrue(label.contains(AmountFormatter.format(minorUnits: 2_500, currency: "USD")), label)
        XCTAssertFalse(TripLabels.spent(item, hidden: true).contains("30"))
        XCTAssertEqual(TripLabels.name("Test Trip 2027", hidden: true), "Test Trip ••••")
    }
}
