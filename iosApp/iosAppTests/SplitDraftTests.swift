import Shared
import XCTest
@testable import iosApp

/// The split sheet's draft: what Save waits for and what it writes. Every amount is made up.
final class SplitDraftTests: XCTestCase {
    private let us = Locale(identifier: "en_US")
    private let categories = ["Groceries", "Shopping", "Bills & Utilities", "Others"]

    private func draft(_ total: Int64, _ currency: String, saved: [SharedTransactionSplit] = []) -> SplitDraft {
        SplitDraft(totalMinor: total, currency: currency, category: "Shopping", saved: saved, categories: categories, locale: us)
    }

    func testANewSplitStartsAsTwoBalancedHalves() {
        let split = draft(10005, "KWD")
        XCTAssertEqual(split.parts.map(\.category), ["Shopping", "Others"])
        XCTAssertEqual(split.parts.map(\.amountText), ["5.003", "5.002"])
        XCTAssertEqual(split.remainingMinor, 0)
        XCTAssertNil(split.problem)
    }

    func testAZeroDecimalAmountSplitsIntoWholeUnits() {
        // ¥101 is stored as 10100 minor units but typed without decimals.
        let split = draft(10100, "JPY")
        XCTAssertEqual(split.parts.map(\.amountText), ["51", "50"])
        XCTAssertNil(split.problem)
        XCTAssertTrue(SplitDraft.canSplit(totalMinor: 200, currency: "JPY"))
        XCTAssertFalse(SplitDraft.canSplit(totalMinor: 100, currency: "JPY"), "¥1 has no two parts above zero")
        XCTAssertFalse(SplitDraft.canSplit(totalMinor: 250, currency: "JPY"), "¥2.50 has no whole-yen parts that add up")
        XCTAssertTrue(SplitDraft.canSplit(totalMinor: 2, currency: "USD"))
        XCTAssertFalse(SplitDraft.canSplit(totalMinor: 1, currency: "USD"))
    }

    func testSaveWaitsUntilThePartsAddUpInMinorUnits() {
        var split = draft(10005, "KWD")
        split.parts[0].category = "Groceries"
        split.parts[0].amountText = "3.001"
        split.parts[1].category = "Bills & Utilities"
        split.parts[1].amountText = "7.003"
        XCTAssertEqual(split.remainingMinor, 1)
        XCTAssertNotNil(split.problem)

        split.parts[1].amountText = "7.005"
        XCTAssertEqual(split.remainingMinor, -1)
        XCTAssertNotNil(split.problem)

        split.parts[1].amountText = "7.004"
        XCTAssertEqual(split.remainingMinor, 0)
        XCTAssertNil(split.problem)
        XCTAssertEqual(split.splits?.map(\.amountMinor), [3001, 7004])
        XCTAssertEqual(split.splits?.map(\.category), ["Groceries", "Bills & Utilities"])
    }

    func testAnUnreadableOrEmptyPartBlocksSave() {
        var split = draft(1000, "USD")
        split.parts[1].amountText = "1.234" // three decimals in a two-decimal currency
        XCTAssertNil(split.remainingMinor)
        XCTAssertNotNil(split.problem)

        split.parts[0].amountText = "10"
        split.parts[1].amountText = ""
        XCTAssertEqual(split.remainingMinor, 0)
        XCTAssertNotNil(split.problem, "a part of zero is refused even when the sum matches")
    }

    func testAnAddedPartTakesWhatIsLeftInAnUnusedCategory() {
        var split = draft(1000, "USD")
        split.parts[0].amountText = "6"
        split.parts[1].amountText = "1.5"
        split.addPart(from: categories)
        XCTAssertEqual(split.parts.count, 3)
        XCTAssertEqual(split.parts[2].category, "Groceries")
        XCTAssertEqual(split.parts[2].amountText, "2.50")
        XCTAssertNil(split.problem)
        XCTAssertTrue(split.canRemovePart)

        split.addPart(from: categories)
        XCTAssertEqual(split.parts[3].amountText, "", "nothing left to share out")
        XCTAssertFalse(split.canAddPart(from: categories), "every category is used")
    }

    func testAPartsPickerLeavesOutCategoriesOtherPartsUse() {
        let split = draft(1000, "USD")
        XCTAssertEqual(split.categories(for: split.parts[0], from: categories), ["Groceries", "Shopping", "Bills & Utilities"])
        XCTAssertFalse(split.canRemovePart, "a split keeps two parts")
    }

    func testASavedSplitReopensAsSaved() {
        let saved = [
            SharedTransactionSplit(category: "Groceries", amountMinor: 3001),
            SharedTransactionSplit(category: "Bills & Utilities", amountMinor: 7004)
        ]
        let split = draft(10005, "KWD", saved: saved)
        XCTAssertEqual(split.parts.map(\.category), ["Groceries", "Bills & Utilities"])
        XCTAssertEqual(split.parts.map(\.amountText), ["3.001", "7.004"])
        XCTAssertEqual(split.splits, saved)
    }
}
