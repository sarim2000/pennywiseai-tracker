import Foundation
import Security
import Shared
import SwiftUI

struct FolderBackupDestination: Codable, Sendable {
    let bookmark: Data
    let name: String

    init(bookmark: Data, name: String) {
        self.bookmark = bookmark
        self.name = name
    }

    init(url: URL) throws {
        guard url.startAccessingSecurityScopedResource() else { throw FolderBackupFailure.folderUnavailable }
        defer { url.stopAccessingSecurityScopedResource() }
        guard try url.resourceValues(forKeys: [.isDirectoryKey]).isDirectory == true else {
            throw FolderBackupFailure.folderUnavailable
        }
        let data = try url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil)
        self.init(bookmark: data, name: url.lastPathComponent)
    }

    func checkAccess() throws {
        try withAccess { _ in }
    }

    func write(_ data: Data, encrypted: Bool, at time: Date) throws {
        try withAccess { url in
            var error: NSError?
            var result: Result<Void, Error>?
            NSFileCoordinator().coordinate(writingItemAt: url, options: [], error: &error) { folder in
                result = Result {
                    try FolderBackupFile.write(data, encrypted: encrypted, at: time, in: folder)
                }
            }
            guard error == nil, let result else { throw FolderBackupFailure.folderUnavailable }
            do {
                try result.get()
            } catch {
                throw FolderBackupFailure.writeFailed
            }
        }
    }

    private func withAccess(_ work: (URL) throws -> Void) throws {
        var stale = false
        let url: URL
        do {
            url = try URL(resolvingBookmarkData: bookmark, options: .withoutUI, bookmarkDataIsStale: &stale)
        } catch {
            throw FolderBackupFailure.folderUnavailable
        }
        guard !stale, url.startAccessingSecurityScopedResource() else { throw FolderBackupFailure.folderUnavailable }
        defer { url.stopAccessingSecurityScopedResource() }
        guard (try? url.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true else {
            throw FolderBackupFailure.folderUnavailable
        }

        try work(url)
    }
}

enum FolderBackupFile {
    @discardableResult
    static func write(_ data: Data, encrypted: Bool, at time: Date, in folder: URL) throws -> URL {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyy-MM-dd'T'HHmmss'Z'"
        // Each successful run produces a new file. A provider or another device may already
        // have written a file with the same date and time.
        let name = "PennyWise-iPhone-\(formatter.string(from: time))-\(UUID().uuidString)"
        let url = folder.appendingPathComponent(name).appendingPathExtension(encrypted ? "pennywisebackup" : "json")
        try data.write(to: url, options: [.atomic, .completeFileProtection])
        return url
    }
}

enum FolderBackupFailure: String, Codable, LocalizedError, Sendable {
    case folderUnavailable, passphraseUnavailable, invalidPassphrase, archiveFailed, writeFailed, settingsUnavailable

    var errorDescription: String? {
        switch self {
        case .folderUnavailable: String(localized: "PennyWise can’t access this folder. Choose it again in Files.")
        case .passphraseUnavailable: String(localized: "The saved passphrase is unavailable. Set a passphrase again.")
        case .invalidPassphrase: String(localized: "Enter and confirm a longer passphrase.")
        case .archiveFailed: String(localized: "PennyWise couldn’t create the backup. Try again.")
        case .writeFailed: String(localized: "This folder couldn’t save the backup. Check its availability and free space.")
        case .settingsUnavailable: String(localized: "PennyWise couldn’t save the folder backup settings.")
        }
    }
}

struct FolderBackupConfiguration: Codable, Sendable {
    let destination: FolderBackupDestination
    let daily: Bool
    let includeReceipts: Bool
    let keychainID: UUID?
    var lastBackup: Date?
    var lastOmittedReceipts: Int?
    var failure: FolderBackupFailure?

    var encrypted: Bool { keychainID != nil }

    static func isDue(lastBackup: Date?, at now: Date, calendar: Calendar = .current) -> Bool {
        guard let lastBackup else { return true }
        return lastBackup < now && !calendar.isDate(lastBackup, inSameDayAs: now)
    }
}

struct FolderBackupStore: Sendable {
    let directory: URL

    static func appStorage(profileID: String = LocalLedgerProfile.personalID) -> Self {
        let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let root = appSupport.appendingPathComponent("FolderBackup", isDirectory: true)
        return Self(directory: profileID == LocalLedgerProfile.personalID ? root : root.appendingPathComponent(profileID, isDirectory: true))
    }

    private var file: URL { directory.appendingPathComponent("settings.json") }

    func load() -> FolderBackupConfiguration? {
        guard let data = try? Data(contentsOf: file) else { return nil }
        return try? JSONDecoder().decode(FolderBackupConfiguration.self, from: data)
    }

    func save(_ settings: FolderBackupConfiguration) throws {
        var folder = directory
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [
            .protectionKey: FileProtectionType.complete
        ])
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try folder.setResourceValues(values)
        try JSONEncoder().encode(settings).write(to: file, options: [.atomic, .completeFileProtection])
    }

    func forget() throws {
        if FileManager.default.fileExists(atPath: file.path) { try FileManager.default.removeItem(at: file) }
    }
}

protocol FolderBackupSecrets: Sendable {
    func save(_ passphrase: String, for id: UUID) throws
    func read(_ id: UUID) throws -> String
    func remove(_ id: UUID)
}

struct FolderBackupKeychain: FolderBackupSecrets {
    var profileID = LocalLedgerProfile.personalID

    private var service: String {
        let prefix = (Bundle.main.bundleIdentifier ?? "PennyWise") + ".FolderBackup"
        return profileID == LocalLedgerProfile.personalID ? prefix : "\(prefix).\(profileID)"
    }

    private func identity(_ id: UUID) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: id.uuidString
        ]
    }

    func save(_ passphrase: String, for id: UUID) throws {
        var item = identity(id)
        item[kSecValueData as String] = Data(passphrase.utf8)
        item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(item as CFDictionary, nil) == errSecSuccess else { throw FolderBackupFailure.passphraseUnavailable }
    }

    func read(_ id: UUID) throws -> String {
        var query = identity(id)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data, let passphrase = String(data: data, encoding: .utf8) else {
            throw FolderBackupFailure.passphraseUnavailable
        }
        return passphrase
    }

    func remove(_ id: UUID) {
        SecItemDelete(identity(id) as CFDictionary)
    }

    func eraseProfileSecrets() throws {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
        ]
        let result = SecItemDelete(query as CFDictionary)
        guard result == errSecSuccess || result == errSecItemNotFound else {
            throw FolderBackupFailure.passphraseUnavailable
        }
    }
}

@MainActor
final class FolderBackup: ObservableObject {
    enum Protection {
        case unencrypted
        case keepSavedPassphrase
        case newPassphrase(String)
    }

    private static var backups: [String: FolderBackup] = [:]
    static var shared: FolderBackup { forProfile(PennyWiseSharedFacade.companion.shared) }

    static func forProfile(_ facade: PennyWiseSharedFacade) -> FolderBackup {
        if let backup = backups[facade.profileId], backup.facade === facade { return backup }
        let backup = FolderBackup(
            store: .appStorage(profileID: facade.profileId),
            secrets: FolderBackupKeychain(profileID: facade.profileId),
            facade: facade
        )
        backups[facade.profileId] = backup
        return backup
    }

    @Published private(set) var settings: FolderBackupConfiguration?
    @Published private(set) var isRunning = false

    private let store: FolderBackupStore
    private let secrets: any FolderBackupSecrets
    private let facade: PennyWiseSharedFacade

    init(
        store: FolderBackupStore = .appStorage(), secrets: any FolderBackupSecrets = FolderBackupKeychain(),
        facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared
    ) {
        self.store = store
        self.secrets = secrets
        self.facade = facade
        settings = store.load()
    }

    func configure(
        destination: FolderBackupDestination, daily: Bool, includeReceipts: Bool, protection: Protection
    ) throws {
        guard !isRunning, facade.isCurrentProfileScope else { return }
        let old = settings
        let key: UUID?
        var allocated: UUID?
        switch protection {
        case .unencrypted:
            key = nil
        case .keepSavedPassphrase:
            guard let existing = old?.keychainID else { throw FolderBackupFailure.passphraseUnavailable }
            _ = try secrets.read(existing)
            key = existing
        case .newPassphrase(let passphrase):
            guard passphrase.utf16.count >= AndroidBackupReader.minimumNewPassphraseLength else {
                throw FolderBackupFailure.invalidPassphrase
            }
            let new = UUID()
            try secrets.save(passphrase, for: new)
            allocated = new
            key = new
        }
        let sameFolder = old?.destination.bookmark == destination.bookmark
        let next = FolderBackupConfiguration(
            destination: destination, daily: daily, includeReceipts: includeReceipts, keychainID: key,
            lastBackup: sameFolder ? old?.lastBackup : nil,
            lastOmittedReceipts: sameFolder ? old?.lastOmittedReceipts : nil,
            failure: nil
        )
        do {
            try store.save(next)
            settings = next
        } catch {
            if let allocated { secrets.remove(allocated) }
            throw FolderBackupFailure.settingsUnavailable
        }
        if let previous = old?.keychainID, previous != key { secrets.remove(previous) }
    }

    func forget() throws {
        guard !isRunning, facade.isCurrentProfileScope else { return }
        do {
            try store.forget()
        } catch {
            throw FolderBackupFailure.settingsUnavailable
        }
        if let key = settings?.keychainID { secrets.remove(key) }
        settings = nil
    }

    func runIfDue() async {
        guard let settings, settings.daily, FolderBackupConfiguration.isDue(lastBackup: settings.lastBackup, at: .now) else { return }
        await runNow()
    }

    func runNow() async {
        guard !isRunning, facade.isCurrentProfileScope, let settings, !AppLockManager.shared.isLocked,
              UIApplication.shared.applicationState == .active, UIApplication.shared.isProtectedDataAvailable else { return }
        isRunning = true
        defer { isRunning = false }
        let facade = self.facade
        let receipts = TransactionReceiptStore.forLedger(facade)
        let preferences = NativeBackupPreferences.capture(profileId: facade.profileId)
        let startedAt = Date.now
        let secrets = self.secrets
        var updated = settings
        do {
            let archive = try await Task.detached(priority: .utility) { () -> NativeBackupArchive in
                try settings.destination.checkAccess()
                let passphrase = try settings.keychainID.map { try secrets.read($0) }
                guard let snapshot = facade.exportBackupWithIds() else {
                    throw FolderBackupFailure.archiveFailed
                }
                let native = try await NativeBackupArchive.encode(
                    snapshot, preferences: preferences, includeReceipts: settings.includeReceipts,
                    receiptStore: receipts, at: startedAt
                )
                let data = try passphrase.map { try AndroidBackupReader.encrypt(native.data, passphrase: $0) } ?? native.data
                return NativeBackupArchive(data: data, omittedReceipts: native.omittedReceipts)
            }.value
            try Task.checkCancellation()
            guard facade.isCurrentProfileScope, UIApplication.shared.applicationState == .active, UIApplication.shared.isProtectedDataAvailable,
                  !AppLockManager.shared.isLocked else { return }
            try await Task.detached(priority: .utility) {
                guard facade.isCurrentProfileScope else { throw CancellationError() }
                try settings.destination.write(archive.data, encrypted: settings.encrypted, at: startedAt)
            }.value
            updated.lastBackup = .now
            updated.lastOmittedReceipts = archive.omittedReceipts
            updated.failure = nil
        } catch is CancellationError {
            return
        } catch {
            updated.failure = error as? FolderBackupFailure ?? .archiveFailed
        }
        guard facade.isCurrentProfileScope else { return }
        do {
            try store.save(updated)
        } catch {
            updated.failure = .settingsUnavailable
        }
        self.settings = updated
    }

    func eraseProfileState() async throws {
        // An external backup already being written was explicitly requested.
        // Let it finish in its chosen folder before removing local state.
        while isRunning { try await Task.sleep(for: .milliseconds(50)) }
        if let keychain = secrets as? FolderBackupKeychain {
            try keychain.eraseProfileSecrets()
        } else if let id = settings?.keychainID {
            secrets.remove(id)
        }
        try store.forget()
        settings = nil
        Self.backups[facade.profileId] = nil
    }
}

struct FolderBackupLifecycle: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @AppStorage("hasCompletedOnboarding") private var onboarded = false
    @ObservedObject private var backup = FolderBackup.shared

    private var ready: Bool { scenePhase == .active && onboarded && !appLock.isLocked }

    func body(content: Content) -> some View {
        content.task(id: ready) {
            if ready { await backup.runIfDue() }
        }
    }
}
