import XCTest
@testable import iosApp

final class FolderBackupTests: XCTestCase {
    func testFolderBackupsCatchUpOncePerLocalCalendarDay() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Amman") ?? .gmt
        guard let first = calendar.date(from: DateComponents(year: 2026, month: 6, day: 1, hour: 20)),
              let next = calendar.date(byAdding: .day, value: 1, to: first) else {
            return XCTFail("Could not create test dates")
        }
        XCTAssertTrue(FolderBackupConfiguration.isDue(lastBackup: nil, at: first, calendar: calendar))
        XCTAssertFalse(FolderBackupConfiguration.isDue(lastBackup: first, at: first.addingTimeInterval(600), calendar: calendar))
        XCTAssertFalse(FolderBackupConfiguration.isDue(lastBackup: next, at: first, calendar: calendar))
        XCTAssertTrue(FolderBackupConfiguration.isDue(lastBackup: first, at: next, calendar: calendar))
    }

    @MainActor
    func testSettingsPersistOnlyCredentialReferenceAndClearReplacedKeys() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let secrets = FakeSecrets()
        let store = FolderBackupStore(directory: directory)
        let destination = FolderBackupDestination(bookmark: Data([1, 2, 3]), name: "Test Folder")
        let backup = FolderBackup(store: store, secrets: secrets)
        let passphrase = "Synthetic Passphrase for Test"
        try backup.configure(destination: destination, daily: true, includeReceipts: false, protection: .newPassphrase(passphrase))

        let key = try XCTUnwrap(backup.settings?.keychainID)
        let saved = try Data(contentsOf: directory.appendingPathComponent("settings.json"))
        XCTAssertFalse(String(decoding: saved, as: UTF8.self).contains(passphrase))
        XCTAssertEqual(try secrets.read(key), passphrase)
        let reopened = FolderBackup(store: store, secrets: secrets)
        XCTAssertEqual(reopened.settings?.keychainID, key)
        try reopened.configure(destination: destination, daily: false, includeReceipts: false, protection: .keepSavedPassphrase)
        XCTAssertEqual(reopened.settings?.keychainID, key)
        try reopened.configure(destination: destination, daily: false, includeReceipts: false, protection: .unencrypted)
        XCTAssertThrowsError(try secrets.read(key))
        try reopened.forget()
        XCTAssertNil(store.load())
    }

    @MainActor
    func testFailedSettingsWriteRemovesNewCredential() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let invalid = directory.appendingPathComponent("not-a-directory")
        try Data([1]).write(to: invalid)
        let secrets = FakeSecrets()
        let backup = FolderBackup(store: FolderBackupStore(directory: invalid), secrets: secrets)
        let destination = FolderBackupDestination(bookmark: Data([4, 5, 6]), name: "Test Folder")
        XCTAssertThrowsError(try backup.configure(
            destination: destination, daily: true, includeReceipts: false, protection: .newPassphrase("Synthetic Test Passphrase")
        ))
        XCTAssertEqual(secrets.count, 0)
        XCTAssertNil(backup.settings)
    }

    func testFolderWriterKeepsPreviousBackups() throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let time = Date(timeIntervalSince1970: 1_000)
        let first = try FolderBackupFile.write(Data("first".utf8), encrypted: false, at: time, in: directory)
        let second = try FolderBackupFile.write(Data("second".utf8), encrypted: true, at: time, in: directory)
        XCTAssertEqual(first.pathExtension, "json")
        XCTAssertEqual(second.pathExtension, "pennywisebackup")
        XCTAssertNotEqual(first, second)
        XCTAssertEqual(try String(contentsOf: first, encoding: .utf8), "first")
        XCTAssertEqual(try String(contentsOf: second, encoding: .utf8), "second")
    }

    private func temporaryDirectory() throws -> URL {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false)
        return directory
    }
}

private final class FakeSecrets: FolderBackupSecrets, @unchecked Sendable {
    private let lock = NSLock()
    private var passphrases: [UUID: String] = [:]

    var count: Int { lock.withLock { passphrases.count } }

    func save(_ passphrase: String, for id: UUID) throws {
        lock.withLock { passphrases[id] = passphrase }
    }

    func read(_ id: UUID) throws -> String {
        try lock.withLock {
            guard let passphrase = passphrases[id] else { throw FolderBackupFailure.passphraseUnavailable }
            return passphrase
        }
    }

    func remove(_ id: UUID) {
        lock.withLock { _ = passphrases.removeValue(forKey: id) }
    }
}
