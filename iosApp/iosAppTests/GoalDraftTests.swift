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

    @MainActor
    func testExistingTransactionSharesAcrossGoalsAndLoanRepayments() async throws {
        let facade = PennyWiseSharedFacade.companion.shared
        let goalUID = UUID().uuidString
        let loanUID = UUID().uuidString
        let merchant = "Planning fixture \(UUID().uuidString)"
        let recordedAt = Date().addingTimeInterval(-120).epochMillis
        XCTAssertNil(facade.createGoal(
            uid: goalUID, name: "Goal fixture", targetMinor: 5_000, currency: "JOD",
            alreadySavedMinor: 0, dueEpochMillis: nil
        ))
        let goal = try XCTUnwrap(facade.getGoals().first { $0.uid == goalUID })
        defer { _ = facade.deleteGoal(id: goal.id) }
        XCTAssertNil(facade.createLoan(
            uid: loanUID, personName: "Loan fixture", isLent: false, amountMinor: 5_000,
            currency: "JOD", note: nil, occurredAtEpochMillis: recordedAt
        ))
        let loan = try XCTUnwrap(facade.getLoans().first { $0.uid == loanUID })
        defer { _ = facade.deleteLoan(id: loan.id) }
        let added = facade.addTransactionAndLoadHome(
            merchantName: merchant, category: "Others", amountMinor: 1_005, note: nil,
            currency: "JOD", transactionType: "EXPENSE", occurredAtEpochMillis: recordedAt,
            bankName: nil, accountLast4: nil
        )
        XCTAssertNil(added.lastError)
        let source = try XCTUnwrap(facade.getAllTransactions().first { $0.merchantName == merchant })
        defer { _ = facade.deleteTransaction(transactionId: source.transactionId) }
        let contribution = try await PlanningLinks.shared.addGoalContribution(
            uid: UUID().uuidString, goalId: goal.id, transactionId: source.transactionId, amountMinor: 600, note: nil
        )
        XCTAssertNil(contribution)
        let candidates = try await PlanningLinks.shared.loanCandidates(loanId: loan.id)
        XCTAssertEqual(candidates.first { $0.transaction.transactionId == source.transactionId }?.availableMinor, 405)
        let declined = try await PlanningLinks.shared.addLoanRepayment(
            uid: UUID().uuidString, loanId: loan.id, transactionId: source.transactionId, amountMinor: 406, note: nil
        )
        XCTAssertNotNil(declined)

        let paymentUID = UUID().uuidString
        let paid = try await PlanningLinks.shared.addLoanRepayment(
            uid: paymentUID, loanId: loan.id, transactionId: source.transactionId, amountMinor: 405, note: nil
        )
        XCTAssertNil(paid)
        let retry = try await PlanningLinks.shared.addLoanRepayment(
            uid: paymentUID, loanId: loan.id, transactionId: source.transactionId, amountMinor: 405, note: nil
        )
        XCTAssertNil(retry)
        let payments = facade.getLoanPayments(loanId: loan.id)
        XCTAssertEqual(payments.map(\.amountMinor), [405])
        XCTAssertEqual(payments.first?.transactionId?.int64Value, source.transactionId)
        XCTAssertEqual(facade.getAllTransactions().filter { $0.merchantName == merchant }.count, 1)
    }
}
