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

    private func utcMidnight(_ y: Int, _ m: Int, _ d: Int) -> Int64 {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(identifier: "UTC")!
        return utc.date(from: DateComponents(year: y, month: m, day: d))!.epochMillis
    }

    /// A trip whose days were picked in [calendar]'s time zone.
    private func trip(start: Date?, end: Date?) -> SharedTripItem {
        SharedTripItem(
            id: 1, uid: "trip-1", name: "Test Trip", note: nil,
            startEpochMillis: start.map { KotlinLong(value: TripDraft.stored(day: $0, calendar: calendar)) },
            endEpochMillis: end.map { KotlinLong(value: TripDraft.stored(day: $0, calendar: calendar)) },
            transactionCount: 0, spent: [], automaticAssignment: false
        )
    }

    private func row(_ id: Int64, type: String = "EXPENSE", refund: Bool = false) -> SharedRecentTransactionItem {
        SharedRecentTransactionItem(
            transactionId: id, merchantName: "Test Shop", category: "Travel", amountMinor: 10_005, currency: "JOD",
            transactionType: type, occurredAtEpochMillis: 0, note: nil, bankName: nil, accountLast4: nil,
            isRefund: refund, excludedFromAnalytics: false, splits: [], transferPairId: nil, isTransferIn: false, reimbursementStatus: nil, billShareMinor: 0, billRepaymentMinor: 0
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

    func testTheDaysAreStoredAsTheirDatesAndTheLastCantComeFirst() {
        var draft = TripDraft(today: day(2027, 3, 12), calendar: calendar)
        draft.name = "Test Trip"
        draft.hasDates = true
        draft.firstDay = day(2027, 3, 12, hour: 15)
        draft.lastDay = day(2027, 3, 15, hour: 9)
        // Midnight UTC of each date, whatever the time zone they were picked in.
        XCTAssertEqual(draft.days?.first, utcMidnight(2027, 3, 12))
        XCTAssertEqual(draft.days?.last, utcMidnight(2027, 3, 15))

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
        XCTAssertEqual(draft.firstDay, day(2027, 3, 12))
        XCTAssertEqual(draft.lastDay, day(2027, 3, 15))
        XCTAssertEqual(draft.days?.first, stored.startEpochMillis?.int64Value)
        XCTAssertEqual(draft.days?.last, stored.endEpochMillis?.int64Value)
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

    func testATripKeepsItsDaysInAnotherTimeZone() throws {
        // Picked in Amman, read in Los Angeles: still 12 to 15 March, and the span is those days there.
        let stored = trip(start: day(2027, 3, 12), end: day(2027, 3, 15))
        var la = Calendar(identifier: .gregorian)
        la.timeZone = TimeZone(identifier: "America/Los_Angeles")!
        let laDay = { (d: Int, hour: Int) in la.date(from: DateComponents(year: 2027, month: 3, day: d, hour: hour))! }
        let draft = TripDraft(trip: stored, calendar: la)
        XCTAssertEqual(draft.firstDay, laDay(12, 0))
        XCTAssertEqual(draft.lastDay, laDay(15, 0))
        let period = try XCTUnwrap(TripDraft.period(of: stored, calendar: la))
        XCTAssertTrue(period.contains(epochMillis: laDay(12, 0).epochMillis))
        XCTAssertTrue(period.contains(epochMillis: laDay(15, 23).epochMillis))
        XCTAssertFalse(period.contains(epochMillis: laDay(11, 23).epochMillis))
        XCTAssertFalse(period.contains(epochMillis: laDay(16, 0).epochMillis))
        XCTAssertEqual(
            TripDraft.datesLabel(of: stored, calendar: la, locale: Locale(identifier: "en_US")),
            TripDraft.datesLabel(of: stored, calendar: calendar, locale: Locale(identifier: "en_US"))
        )
    }

    func testTheSpanEndsAtMidnightWhenTheLastDayStartsLate() throws {
        // In Santiago the clocks went forward at midnight on 7 September 2025, so that day began at
        // 01:00. The day after still begins at 00:00, and its first hour isn't in the trip.
        var santiago = Calendar(identifier: .gregorian)
        santiago.timeZone = TimeZone(identifier: "America/Santiago")!
        let first = santiago.startOfDay(for: santiago.date(from: DateComponents(year: 2025, month: 9, day: 7, hour: 12))!)
        let item = SharedTripItem(
            id: 1, uid: "trip-1", name: "Test Trip", note: nil,
            startEpochMillis: KotlinLong(value: TripDraft.stored(day: first, calendar: santiago)),
            endEpochMillis: KotlinLong(value: TripDraft.stored(day: first, calendar: santiago)),
            transactionCount: 0, spent: [], automaticAssignment: false
        )
        let period = try XCTUnwrap(TripDraft.period(of: item, calendar: santiago))
        let nextMidnight = santiago.date(from: DateComponents(year: 2025, month: 9, day: 8, hour: 0, minute: 30))!
        XCTAssertTrue(period.contains(epochMillis: first.epochMillis))
        XCTAssertFalse(period.contains(epochMillis: nextMidnight.epochMillis))
    }

    func testAnUndatedGroupStartsWithoutSelectingAnyTransactions() {
        let candidates = TripCandidates(rows: [row(1), row(2)], suggest: false)
        XCTAssertEqual(candidates.rows.count, 2)
        XCTAssertTrue(candidates.selectedIds.isEmpty)
    }

    func testAnOptedOutRowNeedsExplicitSelectionWhenReviewingTripCandidates() {
        var candidates = TripCandidates(rows: [row(1), row(2)], exclusions: [2])
        XCTAssertEqual(candidates.selectedIds, [1])
        candidates.toggle(row(2))
        XCTAssertEqual(candidates.selectedIds, [1, 2])
    }

    func testAnOpenEndedTripKeepsItsFirstDayAndStaysActive() {
        let item = SharedTripItem(
            id: 1, uid: "trip-open", name: "Open trip fixture", note: nil,
            startEpochMillis: KotlinLong(value: utcMidnight(2027, 3, 12)), endEpochMillis: nil,
            transactionCount: 0, spent: [], automaticAssignment: true
        )
        let draft = TripDraft(trip: item, calendar: calendar)
        XCTAssertTrue(draft.hasDates)
        XCTAssertFalse(draft.hasLastDay)
        XCTAssertNil(draft.days?.last)
        XCTAssertFalse(TripDraft.isAutomaticActive(item, today: day(2027, 3, 11), calendar: calendar))
        XCTAssertTrue(TripDraft.isAutomaticActive(item, today: day(2027, 3, 20), calendar: calendar))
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
            spent: [CurrencyTotal(currency: "JOD", amountMinor: 30_005), CurrencyTotal(currency: "USD", amountMinor: 2_500)],
            automaticAssignment: false
        )
        let label = TripLabels.spent(item, hidden: false)
        XCTAssertTrue(label.contains(AmountFormatter.format(minorUnits: 30_005, currency: "JOD")), label)
        XCTAssertTrue(label.contains(AmountFormatter.format(minorUnits: 2_500, currency: "USD")), label)
        XCTAssertFalse(TripLabels.spent(item, hidden: true).contains("30"))
        XCTAssertEqual(TripLabels.name("Test Trip 2027", hidden: true), "Test Trip ••••")
    }
}
