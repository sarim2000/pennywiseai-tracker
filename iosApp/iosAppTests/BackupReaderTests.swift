import Shared
import XCTest
@testable import iosApp

/// Which picked files restore and which are refused before anything is written. Every value is made up.
final class BackupReaderTests: XCTestCase {
    private func json(version: Int, amountMinor: Int64 = 1250, currency: String = "JOD", filled: Bool = false) -> Data {
        // `filled` adds one row to every other section, so a refusal is shown to stop all four writes.
        let categories = filled
            ? ##"[{"name": "Test Category", "colorHex": "#336699", "isIncome": false, "isSystem": false, "displayOrder": 0}]"##
            : "[]"
        let budgets = filled
            ? #"[{"name": "Test Budget", "limitMinor": 5000, "periodType": "monthly", "groupType": "LIMIT", "currency": "JOD", "isActive": true, "categoryBreakdowns": []}]"#
            : "[]"
        let accounts = filled
            ? #"[{"bankName": "Test Bank", "accountLast4": "0000", "balanceMinor": 1000, "currency": "JOD", "accountType": "SAVINGS", "isCreditCard": false}]"#
            : "[]"
        return Data("""
        {
          "version": \(version),
          "exportDate": "2026-01-01T00:00:00Z",
          "transactions": [{
            "merchantName": "Test Merchant",
            "category": "Food",
            "amountMinor": \(amountMinor),
            "currency": "\(currency)",
            "transactionType": "EXPENSE",
            "occurredAtEpochMillis": 1767225600000
          }],
          "categories": \(categories),
          "budgets": \(budgets),
          "accounts": \(accounts)
        }
        """.utf8)
    }

    func testAVersionOneBackupReadsAndKeepsItsHundredfoldScaling() throws {
        let payload = try BackupReader.read(json(version: 1, amountMinor: 1250)).get()
        XCTAssertEqual(payload.version, 1)
        let tx = try XCTUnwrap(payload.transactions.first)
        // v1 stored 12.50 JOD as 1250; JOD minor units are thousandths.
        XCTAssertEqual(BackupPayload.minorUnits(tx.amountMinor, currency: tx.currency, version: payload.version), 12_500)
    }

    func testAVersionTwoBackupReadsAsIs() throws {
        let payload = try BackupReader.read(json(version: 2, amountMinor: 10_005)).get()
        XCTAssertEqual(payload.transactions.count, 1)
        let tx = try XCTUnwrap(payload.transactions.first)
        XCTAssertEqual(BackupPayload.minorUnits(tx.amountMinor, currency: tx.currency, version: payload.version), 10_005)
    }

    func testThisBuildReadsWhatItWrites() throws {
        XCTAssertEqual(try BackupReader.read(json(version: BackupPayload.currentVersion)).get().version, BackupPayload.currentVersion)
    }

    func testANewerBackupIsRefusedRatherThanPartlyImported() {
        // A future build may add sections (goals, splits…) that this one would silently drop.
        let future = BackupPayload.currentVersion + 1
        XCTAssertEqual(refusal(json(version: future)), .newerVersion(future))
    }

    func testAnAndroidBackupIsRecognisedByItsFormatHeader() {
        let android = Data("""
        {"_format": "PennyWise Backup v1.3", "_warning": "Synthetic", "metadata": {}, "database": {"transactions": []}}
        """.utf8)
        XCTAssertEqual(refusal(android), .android)
    }

    func testAnEncryptedAndroidBackupIsRecognisedByItsMagic() {
        var encrypted = Data("PWENC".utf8)
        encrypted.append(contentsOf: [1, 1, 0, 4, 0xBA, 0xF0] + Array(repeating: UInt8(7), count: 40))
        XCTAssertEqual(refusal(encrypted), .encryptedAndroid)
    }

    func testOtherFilesAreRefusedAsUnreadable() {
        XCTAssertEqual(refusal(Data()), .unreadable)
        XCTAssertEqual(refusal(Data("not json".utf8)), .unreadable)
        XCTAssertEqual(refusal(Data(#"{"name": "something else"}"#.utf8)), .unreadable)
        // Another app's JSON with a high `version` is not a newer PennyWise backup.
        XCTAssertEqual(refusal(Data(#"{"version": 3, "name": "something else"}"#.utf8)), .unreadable)
        XCTAssertEqual(refusal(Data(#"{"_format": "Another App Export"}"#.utf8)), .unreadable)
        XCTAssertEqual(refusal(json(version: 0)), .unreadable)
        // The right version but a missing section is damaged, not empty.
        XCTAssertEqual(refusal(Data(#"{"version": 2, "exportDate": "2026-01-01"}"#.utf8)), .unreadable)
    }

    func testEveryRefusalSaysNothingWasImported() {
        let all: [BackupReader.Refusal] = [.encryptedAndroid, .android, .newerVersion(9), .unreadable]
        for refusal in all {
            XCTAssertTrue(refusal.message.contains("Nothing was imported"), refusal.message)
        }
    }

    func testARefusedImportWritesNothing() throws {
        let facade = PennyWiseSharedFacade.companion.shared
        func counts() -> [Int] {
            [facade.getAllTransactions().count, facade.getAllCategories().count,
             facade.getAllBudgets().count, facade.getAllAccounts().count]
        }
        // The same rows at a readable version decode in full, so only the refusal keeps them out.
        let readable = try BackupReader.read(json(version: BackupPayload.currentVersion, filled: true)).get()
        XCTAssertEqual([readable.transactions.count, readable.categories.count, readable.budgets.count, readable.accounts.count], [1, 1, 1, 1])

        let before = counts()
        let manager = ExportImportManager()
        let fixtures: [Data] = [
            Data("PWENC".utf8) + Data(repeating: 1, count: 32),
            Data(#"{"_format": "PennyWise Backup v1.3"}"#.utf8),
            json(version: BackupPayload.currentVersion + 1, filled: true),
        ]
        for fixture in fixtures {
            let url = FileManager.default.temporaryDirectory
                .appendingPathComponent("refused-\(UUID().uuidString).json")
            try fixture.write(to: url)
            defer { try? FileManager.default.removeItem(at: url) }
            manager.importBackup(from: url)
            XCTAssertNotNil(manager.importRefusal)
            XCTAssertNil(manager.statusMessage)
            XCTAssertFalse(manager.isImporting)
        }
        XCTAssertEqual(counts(), before)
    }

    private func refusal(_ data: Data) -> BackupReader.Refusal? {
        if case .failure(let refusal) = BackupReader.read(data) { return refusal }
        return nil
    }
}
