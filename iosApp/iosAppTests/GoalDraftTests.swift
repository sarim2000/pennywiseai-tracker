import Shared
import XCTest
@testable import iosApp

/// The goal form and the Add Money sheet: what they read from the fields and when Save is on.
/// Synthetic goals only.
final class GoalDraftTests: XCTestCase {
    private let english = Locale(identifier: "en_US")
    private let german = Locale(identifier: "de_DE")

    private func goal(target: Int64 = 100_000, saved: Int64 = 0, alreadySaved: Int64 = 0, currency: String = "JOD", due: Int64? = nil) -> SharedGoalItem {
        SharedGoalItem(
            id: 1, uid: "goal-1", name: "Test Goal", targetMinor: target, currency: currency,
            alreadySavedMinor: alreadySaved, savedMinor: saved, progress: 0, dueEpochMillis: due.map { KotlinLong(value: $0) },
            isArchived: false, contributionCount: 0, createdAtEpochMillis: 0
        )
    }

    func testThreeDecimalTargetIsReadInFils() {
        var draft = GoalDraft(currency: "JOD", locale: english)
        draft.name = "Test Goal"
        draft.targetText = "10.005"
        XCTAssertEqual(draft.targetMinor, 10005)
        XCTAssertEqual(draft.alreadySavedMinor, 0)
        XCTAssertTrue(draft.canSave)
    }

    func testCommaKeyboardReadsTheSameAmount() {
        var draft = GoalDraft(currency: "EUR", locale: german)
        draft.targetText = "12,75"
        XCTAssertEqual(draft.targetMinor, 1275)
    }

    func testSaveWaitsForANameAndATargetAboveZero() {
        var draft = GoalDraft(currency: "USD", locale: english)
        draft.targetText = "50"
        XCTAssertFalse(draft.canSave, "no name")
        draft.name = "  "
        XCTAssertFalse(draft.canSave, "a blank name")
        draft.name = "Test Goal"
        XCTAssertTrue(draft.canSave)
        draft.targetText = "0"
        XCTAssertFalse(draft.canSave)
        XCTAssertEqual(draft.targetProblem, "The target must be above zero.")
        draft.targetText = ""
        XCTAssertNil(draft.targetProblem, "an empty field isn't scolded")
        XCTAssertFalse(draft.canSave)
    }

    func testAlreadySavedCantBeNegative() {
        var draft = GoalDraft(currency: "USD", locale: english)
        draft.name = "Test Goal"
        draft.targetText = "50"
        draft.alreadySavedText = "-5"
        XCTAssertNil(draft.alreadySavedMinor)
        XCTAssertEqual(draft.alreadySavedProblem, "The amount already saved can't be below zero.")
        XCTAssertFalse(draft.canSave)
    }

    func testSwitchingToACurrencyWithFewerDecimalsRefusesRatherThanRounds() {
        var draft = GoalDraft(currency: "JOD", locale: english)
        draft.name = "Test Goal"
        draft.targetText = "1.235"
        draft.currency = "USD"
        XCTAssertNil(draft.targetMinor)
        XCTAssertEqual(draft.targetProblem, "USD keeps 2 decimals. Shorten the amount or pick another currency.")
        XCTAssertFalse(draft.canSave)
    }

    func testEditingLoadsEveryStoredDigitAndKeepsAnUntouchedDate() {
        let due: Int64 = 1_800_000_000_000
        let draft = GoalDraft(goal: goal(target: 10005, alreadySaved: 2500, due: due), locale: english)
        XCTAssertEqual(draft.targetText, "10.005")
        XCTAssertEqual(draft.targetMinor, 10005)
        XCTAssertEqual(draft.alreadySavedMinor, 2500)
        XCTAssertEqual(draft.dueDay?.epochMillis, due)
    }

    func testCurrencyMenuOffersEveryUsableCurrencyOnce() {
        let codes = GoalDraft.currencyOptions(display: "USD", accounts: ["JOD", "JOD", "XAF"], current: "JOD")
        XCTAssertEqual(codes.filter { $0 == "JOD" }.count, 1)
        XCTAssertEqual(Set(codes).count, codes.count, "each code once")
        XCTAssertTrue(codes.contains("XAF"), "an account's currency is offered")
        // JOD is offered with no JOD account, since the app can show it.
        XCTAssertTrue(GoalDraft.currencyOptions(display: "INR", accounts: [], current: "INR").contains("JOD"))
    }

    func testAddedMoneyIsPositiveAndTakenOutIsNegative() {
        var draft = GoalContributionDraft(currency: "JOD", savedMinor: 30_000, locale: english)
        draft.amountText = "10.005"
        XCTAssertEqual(draft.signedMinor, 10005)
        XCTAssertTrue(draft.canSave)
        draft.direction = .takeOut
        XCTAssertEqual(draft.signedMinor, -10005)
        XCTAssertTrue(draft.canSave)
    }

    func testCantTakeOutMoreThanIsSaved() {
        var draft = GoalContributionDraft(currency: "JOD", savedMinor: 5000, locale: english)
        draft.direction = .takeOut
        draft.amountText = "5"
        XCTAssertTrue(draft.canSave, "all of it is fine")
        draft.amountText = "5.001"
        XCTAssertEqual(draft.problem, "That's more than this goal has saved.")
        XCTAssertFalse(draft.canSave)
    }

    func testContributionNeedsAnAmountAboveZero() {
        var draft = GoalContributionDraft(currency: "USD", savedMinor: 0, locale: english)
        XCTAssertFalse(draft.canSave)
        XCTAssertNil(draft.problem)
        draft.amountText = "0"
        XCTAssertEqual(draft.problem, "Enter an amount above zero.")
        draft.amountText = "-3"
        XCTAssertFalse(draft.canSave, "the direction says which way, not a minus sign")
        draft.amountText = "abc"
        XCTAssertEqual(draft.problem, AmountFormatter.invalidAmountMessage)
    }
}
