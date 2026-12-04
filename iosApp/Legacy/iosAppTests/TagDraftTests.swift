import XCTest
@testable import iosApp

/// Picking a transaction's tags before they're saved. Every name is made up.
final class TagDraftTests: XCTestCase {
    func testTheRowsOwnTagsStartTickedAndEveryTagInUseIsOffered() {
        let draft = TagDraft(existing: ["Trip", "Work"], current: ["Work"])
        XCTAssertEqual(draft.options, ["Trip", "Work"])
        XCTAssertEqual(draft.selected, ["Work"])
        XCTAssertTrue(draft.isSelected("work"))
        XCTAssertFalse(draft.isSelected("Trip"))
    }

    func testTypingAnExistingTagInAnotherCaseTicksItInsteadOfAddingASecond() {
        var draft = TagDraft(existing: ["Trip"], current: [])
        XCTAssertTrue(draft.add("  trip "))
        XCTAssertEqual(draft.options, ["Trip"])
        XCTAssertEqual(draft.selected, ["Trip"])
        // Adding it again changes nothing.
        XCTAssertTrue(draft.add("TRIP"))
        XCTAssertEqual(draft.selected, ["Trip"])
    }

    func testANewNameIsAddedTidiedAndTicked() {
        var draft = TagDraft(existing: [], current: [])
        XCTAssertTrue(draft.add(" Summer   Trip "))
        XCTAssertEqual(draft.options, ["Summer Trip"])
        XCTAssertEqual(draft.selected, ["Summer Trip"])
    }

    func testABlankOrTooLongNameIsRefused() {
        var draft = TagDraft(existing: [], current: [])
        XCTAssertFalse(draft.add("   "))
        XCTAssertFalse(draft.add(String(repeating: "a", count: TagDraft.maxLength + 1)))
        XCTAssertTrue(draft.add(String(repeating: "a", count: TagDraft.maxLength)))
        XCTAssertEqual(draft.selected.count, 1)
    }

    func testTogglingUnticksAndTicksAgain() {
        var draft = TagDraft(existing: ["Trip", "Work"], current: ["Trip", "Work"])
        draft.toggle("Trip")
        XCTAssertEqual(draft.selected, ["Work"])
        draft.toggle("Trip")
        XCTAssertEqual(draft.selected, ["Work", "Trip"])
        // Unticked tags stay on offer, so a slip can be undone.
        draft.toggle("Work")
        XCTAssertEqual(draft.options, ["Trip", "Work"])
    }
}
