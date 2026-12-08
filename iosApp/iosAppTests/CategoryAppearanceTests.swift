import XCTest
@testable import iosApp

final class CategoryAppearanceTests: XCTestCase {
    func testIconValidationAcceptsOneEmojiGrapheme() {
        XCTAssertEqual(CategoryIconPreferences.normalizedEmoji(" ☕️ "), "☕️")
        XCTAssertEqual(CategoryIconPreferences.normalizedEmoji("👩🏼‍🔧"), "👩🏼‍🔧")
        XCTAssertEqual(CategoryIconPreferences.normalizedEmoji("🇯🇴"), "🇯🇴")
        XCTAssertEqual(CategoryIconPreferences.normalizedEmoji("1️⃣"), "1️⃣")
        for value in ["", "A", "1", "☕️🍩", "🔧repair", "\u{200D}"] {
            XCTAssertNil(CategoryIconPreferences.normalizedEmoji(value))
        }
    }

    @MainActor
    func testNativeBackupPreferencesApplyOnlyValidatedCategoryIcons() async throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }

        let data = Data(#"{"categoryIcons":{"Test Groceries":"🛒","Test Invalid":"abcd"}}"#.utf8)
        let restored = try JSONDecoder().decode(NativeBackupPreferences.self, from: data)
        restored.apply(defaults: defaults)
        XCTAssertEqual(CategoryIconPreferences.read(defaults: defaults), ["Test Groceries": "🛒"])

        let old = try JSONDecoder().decode(NativeBackupPreferences.self, from: Data("{}".utf8))
        old.apply(defaults: defaults)
        XCTAssertEqual(CategoryIconPreferences.read(defaults: defaults), ["Test Groceries": "🛒"])

        let cleared = try JSONDecoder().decode(NativeBackupPreferences.self, from: Data(#"{"categoryIcons":{}}"#.utf8))
        cleared.apply(defaults: defaults)
        XCTAssertEqual(CategoryIconPreferences.read(defaults: defaults), [:])
    }
}
