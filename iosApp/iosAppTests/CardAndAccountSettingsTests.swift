import Shared
import XCTest
@testable import iosApp

final class CardAndAccountSettingsTests: XCTestCase {
    func testHomeVisibilityAndMainAccountAreScopedToTheSelectedProfile() throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let main = account("Test Main", "0001")
        let hidden = account("Test Hidden", "0002")
        let ordinary = account("Test Other", "0003")
        let original = [ordinary, main, hidden]
        var preferences = HomeAccountPreferences()
        preferences.toggleMain(main)
        preferences.toggleHidden(hidden)
        HomeAccountPreferences.write(preferences, profileId: "test-profile-a", defaults: defaults)

        let stored = HomeAccountPreferences.read(profileId: "test-profile-a", defaults: defaults)
        XCTAssertEqual(stored.visible(original).map(\.bankName), ["Test Main", "Test Other"])
        let otherProfile = HomeAccountPreferences.read(profileId: "test-profile-b", defaults: defaults)
        XCTAssertEqual(otherProfile.visible(original).map(\.bankName), original.map(\.bankName))
    }

    func testNativeCardSettingsRoundTripAndOlderVersionsStayUnset() throws {
        let archive = Data(#"""
        {
          "version": 15, "exportDate": "2026-06-16T00:00:00Z",
          "categories": [], "budgets": [], "accounts": [], "transactions": [],
          "extras": {
            "cards": [{
              "cardLast4": "0001", "bankName": "Test Bank", "cardType": "CREDIT",
              "isActive": true, "currency": "JOD", "createdAtEpochMillis": 1, "updatedAtEpochMillis": 2,
              "creditLimitMinor": 120000, "statementDay": 31, "dueDay": 7,
              "statementDateEpochMillis": 1780272000000, "statementAmountMinor": 25005
            }]
          }
        }
        """#.utf8)
        let parsed = try BackupReader.read(archive).get().snapshot().get()
        let card = try XCTUnwrap(parsed.extras?.cards?.first)
        XCTAssertEqual(card.creditLimitMinor?.int64Value, 120_000)
        XCTAssertEqual(card.statementAmountMinor?.int64Value, 25_005)
        XCTAssertEqual(card.dueDay?.int32Value, 7)
        XCTAssertEqual(card.statementDateEpochMillis?.int64Value, 1_780_272_000_000)
        XCTAssertFalse(CardBackup(card).row(version: 14).statementSettings.hasSettings)
    }

    private func account(_ bankName: String, _ last4: String) -> SharedAccountItem {
        SharedAccountItem(
            bankName: bankName, accountLast4: last4, balanceMinor: 1_000, currency: "JOD",
            accountType: "SAVINGS", isCreditCard: false, lastUpdatedEpochMillis: 0
        )
    }
}
