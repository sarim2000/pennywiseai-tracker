import Foundation
import SwiftUI
import Shared

enum BackupExportFormat: Hashable, Sendable {
    case iphone, android
}

@MainActor
final class ExportImportManager: ObservableObject {
    @Published var isExporting = false
    @Published var isImporting = false
    @Published var statusMessage: String?
    /// Why the picked file was not imported. Shown as an alert; nothing was written.
    @Published var importRefusal: String?
    /// A readable backup waiting for the user to confirm the proposed change.
    @Published var pendingRestore: PendingRestore?
    @Published private(set) var pendingAndroidSource: AndroidSourceRequest?
    @Published private(set) var needsPassphrase = false
    @Published var portableExport: PortableExport?
    private var encryptedBackup: Data?
    private var portableTempURL: URL?

    struct AndroidSourceRequest: Identifiable {
        let id = UUID()
        let source: SharedAndroidBackupSource
        let timeZoneId: String
    }
    private let facade: PennyWiseSharedFacade
    private let receiptStore: TransactionReceiptStore

    init(
        facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared,
        receiptStore: TransactionReceiptStore? = nil
    ) {
        self.facade = facade
        self.receiptStore = receiptStore ?? .forLedger(facade)
    }

    struct PortableExport: Identifiable, Sendable {
        let url: URL
        let summary: String
        let omitted: String
        let zone: String
        var id: URL { url }
    }

    private struct BackupFile: Sendable {
        let url: URL
        var warning: String?
        var portable: PortableExport?
    }

    struct PendingRestore {
        let snapshot: SharedBackupSnapshot
        /// When the backup was made, so the user can tell which file they picked.
        var madeOn: Date?
        var androidPreview: SharedAndroidBackupPreview?
        var androidTimeZoneId: String?
        var destinationProfileName: String?
        var receipts: [ReceiptArchiveItem] = []
        var omittedReceiptCount = 0
        var preferences: NativeBackupPreferences?

        var isMerge: Bool { androidPreview != nil }

        /// "12 transactions, 3 categories, 1 budget, 2 accounts, 1 savings goal, 2 loans and 1 trip"
        var summary: String {
            var parts = [
                Self.count(snapshot.transactions.count, "transaction"),
                Self.count(snapshot.categories.count, "category", plural: "categories"),
                Self.count(snapshot.budgets.count, "budget"),
                Self.count(snapshot.accounts.count, "account balance checkpoint"),
            ]
            if let goals = snapshot.goals { parts.append(Self.count(goals.count, "savings goal")) }
            if let loans = snapshot.loans { parts.append(Self.count(loans.count, "loan")) }
            if let shares = snapshot.extras?.billShares, !shares.isEmpty { parts.append(Self.count(shares.count, "bill share")) }
            if let trips = snapshot.trips { parts.append(Self.count(trips.count, "trip")) }
            if let subscriptions = snapshot.extras?.subscriptions { parts.append(Self.count(subscriptions.count, "subscription")) }
            if let rules = snapshot.extras?.rules { parts.append(Self.count(rules.count, "rule")) }
            if let cards = snapshot.extras?.cards { parts.append(Self.count(cards.count, "card")) }
            if let payments = snapshot.extras?.cardStatementPayments, !payments.isEmpty {
                parts.append(Self.count(payments.count, "card statement payment"))
            }
            if let recurring = snapshot.extras?.recurringTemplates {
                parts.append(Self.count(recurring.count, "recurring template"))
            }
            if let aliases = snapshot.extras?.merchantAliases {
                parts.append(Self.count(aliases.count, "merchant display name"))
            }
            if let mappings = snapshot.extras?.merchantMappings {
                parts.append(Self.count(mappings.count, String(localized: "saved merchant category"), plural: String(localized: "saved merchant categories")))
            }
            if let rates = snapshot.extras?.manualExchangeRates {
                parts.append(Self.count(rates.count, String(localized: "manual exchange rate"), plural: String(localized: "manual exchange rates")))
            }
            return ListFormatter.localizedString(byJoining: parts)
        }

        /// The confirm alert's message. A backup made before goals (or loans, or trips) were kept
        /// leaves this iPhone's goals (or loans, or trips) alone. Trips it leaves lose their
        /// transactions all the same, since those are replaced.
        var message: String {
            let made = madeOn.map { " from \($0.formatted(date: .abbreviated, time: .omitted))" } ?? ""
            if let androidPreview {
                var lines = [
                    "Ready to merge \(summary)\(made). Existing records with the same identity stay as they are."
                ]
                if let source = androidPreview.sourceProfile, let destinationProfileName {
                    let hidden = AmountPrivacy.isHidden
                    let from = AmountPrivacy.maskAmounts(in: source.name, hidden: hidden)
                    let to = AmountPrivacy.maskAmounts(in: destinationProfileName, hidden: hidden)
                    lines.insert("Merge Android profile \(from) into iPhone profile \(to).", at: 0)
                }
                if androidPreview.includesShared {
                    lines.append("This selection also includes eligible shared Android planning records and settings.")
                }
                if let androidTimeZoneId {
                    let name = androidTimeZoneId.replacingOccurrences(of: "_", with: " ")
                    lines.append("Android dates without a time zone are interpreted in \(name).")
                }
                if androidPreview.skippedRows > 0 {
                    lines.append("\(Self.count(Int(androidPreview.skippedRows), "unreadable or unsupported row")) will be skipped.")
                }
                if androidPreview.omittedDetails > 0 {
                    lines.append("Some Android details are unavailable on iPhone (\(androidPreview.omittedDetails)).")
                }
                if snapshot.extras?.rules?.isEmpty == false {
                    lines.append(String(localized: "Imported rules apply to future captures. iPhone checks blocking rules first and then uses the first matching rule. Past transactions keep their classifications."))
                }
                if snapshot.extras?.recurringTemplates?.isEmpty == false {
                    lines.append("Imported recurring templates start paused. Turn them on in Subscriptions when they should create entries on this iPhone.")
                }
                let unsupported = androidPreview.unsupportedSections
                    .map { (key: Self.sectionName($0.key), count: $0.value.intValue) }
                    .sorted { $0.key < $1.key }
                    .map { "\($0.key) (\($0.count))" }
                if !unsupported.isEmpty {
                    lines.append("Sections skipped: \(ListFormatter.localizedString(byJoining: unsupported)).")
                }
                let excluded = androidPreview.excludedSections
                    .map { (key: Self.sectionName($0.key), count: $0.value.intValue) }
                    .sorted { $0.key < $1.key }
                    .map { "\($0.key) (\($0.count))" }
                if !excluded.isEmpty {
                    lines.append("Outside this selection: \(ListFormatter.localizedString(byJoining: excluded)).")
                }
                if !receipts.isEmpty {
                    lines.append("This backup includes \(Self.count(receipts.count, "receipt")) for matching transactions. Receipts already on this iPhone take precedence.")
                }
                if omittedReceiptCount > 0 {
                    lines.append("\(Self.count(omittedReceiptCount, "unreadable or oversized receipt")) will be skipped.")
                }
                if let templates = androidPreview.taughtTemplates {
                    lines.append("This backup includes \(Self.count(TaughtBankSms.shared.catalog(raw: templates).count, "bank message template")).")
                }
                return lines.joined(separator: "\n\n")
            }
            var replaced = ["transactions", "categories", "budgets", "accounts"]
            var kept: [String] = []
            if snapshot.extras?.subscriptions != nil { replaced.append("subscriptions") } else { kept.append("subscriptions") }
            if snapshot.extras?.rules != nil { replaced.append("rules") } else { kept.append("rules") }
            if snapshot.extras?.cards != nil { replaced.append("cards") } else { kept.append("cards") }
            if snapshot.extras?.recurringTemplates != nil {
                replaced.append("recurring templates")
            } else {
                kept.append("recurring templates")
            }
            if snapshot.extras?.merchantAliases != nil {
                replaced.append("merchant display names")
            }
            if snapshot.extras?.merchantMappings != nil {
                replaced.append(String(localized: "saved merchant categories"))
            } else {
                kept.append(String(localized: "saved merchant categories"))
            }
            if snapshot.extras?.manualExchangeRates != nil {
                replaced.append(String(localized: "manual exchange rates"))
            } else {
                kept.append(String(localized: "manual exchange rates"))
            }
            if snapshot.goals != nil { replaced.append("savings goals") } else { kept.append("savings goals") }
            if snapshot.loans != nil { replaced.append("loans") } else { kept.append("loans") }
            if snapshot.trips != nil { replaced.append("trips") }
            let tripsNote = snapshot.trips == nil ? " Trips stay, without their transactions." : ""
            let keptList = Self.join(kept)
            let keptNote = keptList.isEmpty ? "" : " \(keptList.prefix(1).uppercased() + keptList.dropFirst()) stay as they are."
            let receiptNote = " Receipts on replaced transactions are removed. This backup includes \(Self.count(receipts.count, "receipt"))."
            let omittedNote = omittedReceiptCount > 0 ? " The previous export omitted \(Self.count(omittedReceiptCount, "receipt"))." : ""
            let preferencesNote = preferences == nil ? "" : " Display and bank message settings from the backup will also be applied."
            return "This backup\(made) has \(summary). They replace the \(Self.join(replaced)) on this iPhone.\(keptNote)\(tripsNote)\(receiptNote)\(omittedNote)\(preferencesNote)"
        }

        /// "a, b and c"
        static func join(_ items: [String]) -> String {
            guard let last = items.last, items.count > 1 else { return items.first ?? "" }
            return items.dropLast().joined(separator: ", ") + " and " + last
        }

        static func count(_ n: Int, _ singular: String, plural: String? = nil) -> String {
            "\(n) \(n == 1 ? singular : (plural ?? singular + "s"))"
        }

        private static func sectionName(_ key: String) -> String {
            key.replacingOccurrences(of: "_", with: " ").capitalized
        }
    }

    // MARK: - Export

    func exportBackup(
        from viewController: UIViewController? = nil, passphrase: String? = nil, format: BackupExportFormat = .iphone
    ) {
        guard !isExporting, portableExport == nil, isActiveProfile else { return }
        isExporting = true
        statusMessage = nil
        let preferences = NativeBackupPreferences.capture(profileId: facade.profileId)
        let sourceId = Self.portableSourceId(profileId: facade.profileId)
        let timeZone = TimeZone.current.identifier
        let facade = facade
        let receiptStore = receiptStore

        Task {
            let result = await Task.detached(priority: .userInitiated) {
                do {
                    guard let export = facade.exportBackupWithIds() else {
                        throw BackupReader.Refusal.unreadable
                    }
                    let json: Data
                    let warning: String?
                    let portability: SharedAndroidBackupWriteResult?
                    switch format {
                    case .iphone:
                        let archive = try await NativeBackupArchive.encode(
                            export, preferences: preferences, includeReceipts: true, receiptStore: receiptStore, at: Date()
                        )
                        json = archive.data
                        portability = nil
                        warning = archive.omittedReceipts > 0
                            ? "The backup omitted \(PendingRestore.count(archive.omittedReceipts, "receipt"))." : nil
                    case .android:
                        let archive = await receiptStore.archive(transactionIDs: export.transactionIds.map(\.int64Value))
                        let attachments = archive.items.map {
                            SharedAndroidExportReceipt(transactionIndex: Int32($0.transactionIndex),
                                                       isPdf: $0.data.starts(with: [0x25, 0x50, 0x44, 0x46, 0x2D]),
                                                       dataBase64: $0.data.base64EncodedString())
                        }
                        let portable = SharedAndroidBackupWriter.shared.encodeWithReceipts(
                            export: export, sourceId: sourceId, timeZoneId: timeZone, madeAtEpochMillis: Date().epochMillis,
                            receipts: attachments, omittedReceipts: Int32(archive.omitted),
                            taughtTemplates: preferences.taughtBankMessages ?? ""
                        )
                        guard let text = portable.json else { throw BackupReader.Refusal.unreadable }
                        json = Data(text.utf8)
                        portability = portable
                        warning = nil
                    }
                    let data: Data
                    let fileExtension: String
                    if let passphrase {
                        data = try AndroidBackupReader.encrypt(json, passphrase: passphrase)
                        fileExtension = "pennywisebackup"
                    } else {
                        data = json
                        fileExtension = "json"
                    }
                    let fmt = DateFormatter()
                    fmt.dateFormat = "yyyy-MM-dd"
                    let label = format == .android ? "PennyWise-Android-Backup" : "PennyWise-Backup"
                    let fileName = "\(label)-\(fmt.string(from: Date())).\(fileExtension)"
                    let directory = FileManager.default.temporaryDirectory.appendingPathComponent("PennyWise-\(UUID().uuidString)")
                    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false)
                    let tempURL = directory.appendingPathComponent(fileName)
                    do {
                        try data.write(to: tempURL, options: [.atomic, .completeFileProtection])
                    } catch {
                        try? FileManager.default.removeItem(at: directory)
                        throw error
                    }
                    let report = portability.map { portable in
                        var summary = ListFormatter.localizedString(byJoining: [
                            PendingRestore.count(Int(portable.transactions), "transaction"),
                            PendingRestore.count(Int(portable.categories), "category", plural: "categories"),
                            PendingRestore.count(Int(portable.tags), "tag"),
                            PendingRestore.count(Int(portable.splits), "split"),
                            PendingRestore.count(Int(portable.receipts), "receipt"),
                        ])
                        if !portable.planningSections.isEmpty {
                            summary += "\n\n" + portable.planningSections.sorted { $0.key < $1.key }.map { key, count in
                                "\(key.replacingOccurrences(of: "_", with: " ").capitalized) (\(count.intValue))"
                            }.joined(separator: "\n")
                        }
                        if portable.omittedSections["active state for scheduled income on Android"] != nil {
                            summary += "\n\n" + String(localized: "Active income schedules are hidden in this Android export to prevent automatic deposits after restore.")
                        }
                        if portable.adjustedBudgetBucketLabels > 0 {
                            summary += "\n\n" + String(localized: "When a category has the same name as a transaction-type budget bucket, Android receives a distinct display label for the typed bucket. Both amounts and match rules are preserved.")
                        }
                        if portable.planningSections["loan_repayment_links"] != nil || portable.planningSections["loan_shares"] != nil {
                            summary += "\n\n" + String(localized: "Use an up-to-date Android app to merge loan links into a ledger with matching transactions. On older versions, use a fresh Android ledger to preserve repayment links.")
                        }
                        let omitted = portable.omittedSections.sorted { $0.key < $1.key }.map { key, amount in
                            "\(key.capitalized) (\(amount.intValue))"
                        }.joined(separator: "\n")
                        return PortableExport(url: tempURL, summary: summary, omitted: omitted, zone: timeZone)
                    }
                    return Result<BackupFile, Error>.success(BackupFile(url: tempURL, warning: warning, portable: report))
                } catch {
                    return .failure(error)
                }
            }.value
            isExporting = false
            switch result {
            case .success(let file):
                guard !AppLockManager.shared.isLocked, self.isActiveProfile else {
                    try? FileManager.default.removeItem(at: file.url.deletingLastPathComponent())
                    return
                }
                statusMessage = file.warning
                if let portable = file.portable {
                    portableTempURL = file.url
                    portableExport = portable
                } else {
                    presentShareSheet(fileURL: file.url, from: viewController)
                }
            case .failure:
                statusMessage = "Couldn't export a backup. Please try again."
            }
        }
    }

    func discardPortableExport() {
        portableExport = nil
        if let file = portableTempURL { try? FileManager.default.removeItem(at: file.deletingLastPathComponent()) }
        portableTempURL = nil
    }

    private static func portableSourceId(profileId: String, defaults: UserDefaults = .standard) -> String {
        let key = LocalProfilePreferences.key("androidBackupExportSourceId", profileId: profileId)
        if let value = defaults.string(forKey: key), UUID(uuidString: value) != nil { return value }
        let value = UUID().uuidString.lowercased()
        defaults.set(value, forKey: key)
        return value
    }

    // MARK: - Import

    private var isActiveProfile: Bool {
        facade.isCurrentProfileScope && PennyWiseSharedFacade.companion.shared.profileId == facade.profileId
    }

    private enum PreparedBackup {
        case native(PendingRestore)
        case android(SharedAndroidBackupPreview, String, [ReceiptArchiveItem], Int)
        case androidSource(AndroidSourceRequest)
        case refused(String)
        case locked(Data)
    }

    /// Reads and checks the picked file. Nothing is written until the user confirms.
    @discardableResult
    func importBackup(from url: URL) -> Task<Void, Never> {
        guard !isImporting, isActiveProfile else { return Task {} }
        isImporting = true
        statusMessage = nil
        importRefusal = nil
        cancelRestoreReview()
        cancelPassphrase()

        let zone = TimeZone.current.identifier
        return Task {
            let result = await Task.detached(priority: .userInitiated) {
                Result { try Self.readBackup(at: url, timeZoneId: zone) }
            }.value
            finishPreflight(result)
        }
    }

    private nonisolated static func readBackup(at url: URL, timeZoneId: String) throws -> PreparedBackup {
        let accessing = url.startAccessingSecurityScopedResource()
        defer { if accessing { url.stopAccessingSecurityScopedResource() } }

        return try prepareBackup(Data(contentsOf: url, options: .mappedIfSafe), timeZoneId: timeZoneId, allowLocked: true)
    }

    private nonisolated static func prepareBackup(_ data: Data, timeZoneId: String, allowLocked: Bool) throws -> PreparedBackup {
        switch BackupReader.read(data) {
        case .failure(.android):
            guard let text = String(data: data, encoding: .utf8) else { throw BackupReader.Refusal.unreadable }
            let inspected = SharedAndroidBackupReader.shared.inspect(text: text)
            guard let source = inspected.source else {
                return .refused(inspected.error ?? BackupReader.Refusal.unreadable.message)
            }
            let request = AndroidSourceRequest(source: source, timeZoneId: timeZoneId)
            if source.requiresProfileSelection { return .androidSource(request) }
            guard let profile = source.profiles.first else { throw BackupReader.Refusal.unreadable }
            return prepareAndroidProfile(request, profileId: profile.id, includeShared: true)
        case .failure(.encryptedAndroid):
            guard allowLocked else { throw BackupReader.Refusal.unreadable }
            try AndroidBackupReader.validateEnvelope(data)
            return .locked(data)
        case .success(let payload):
            return .native(PendingRestore(
                snapshot: try payload.snapshot().get(),
                madeOn: ISO8601DateFormatter().date(from: payload.exportDate),
                receipts: payload.receipts ?? [],
                omittedReceiptCount: max(0, payload.omittedReceiptCount ?? 0),
                preferences: payload.preferences
            ))
        case .failure(let refusal):
            throw refusal
        }
    }

    func cancelPassphrase() {
        encryptedBackup = nil
        needsPassphrase = false
    }

    @discardableResult
    func unlockBackup(passphrase: String) -> Task<Void, Never> {
        guard let encryptedBackup, !isImporting, isActiveProfile else { return Task {} }
        cancelPassphrase()
        isImporting = true
        let zone = TimeZone.current.identifier
        return Task {
            let result = await Task.detached(priority: .userInitiated) {
                Result<PreparedBackup, Error> {
                    let plaintext = try AndroidBackupReader.decrypt(encryptedBackup, passphrase: passphrase)
                    return try Self.prepareBackup(plaintext, timeZoneId: zone, allowLocked: false)
                }
            }.value
            finishPreflight(result)
        }
    }

    private nonisolated static func prepareAndroidProfile(
        _ request: AndroidSourceRequest, profileId: Int64, includeShared: Bool
    ) -> PreparedBackup {
        let preview = request.source.preview(profileId: profileId, includeShared: includeShared, timeZoneId: request.timeZoneId)
        let receipts = TransactionReceiptStore.androidArchive(preview.receipts)
        return .android(preview.droppingReceiptPayload(), request.timeZoneId, receipts.items, receipts.omitted)
    }

    @discardableResult
    func chooseAndroidProfile(_ profileId: Int64, includeShared: Bool) -> Task<Void, Never> {
        guard let request = pendingAndroidSource, !isImporting, isActiveProfile else { return Task {} }
        isImporting = true
        return Task {
            let prepared = await Task.detached(priority: .userInitiated) {
                Self.prepareAndroidProfile(request, profileId: profileId, includeShared: includeShared)
            }.value
            guard pendingAndroidSource?.id == request.id else {
                isImporting = false
                return
            }
            finishPreflight(.success(prepared))
            pendingAndroidSource = nil
        }
    }

    var destinationProfileName: String {
        LocalProfilePreferences.catalog().profiles.first { $0.id == facade.profileId }?.name
            ?? String(localized: "Personal")
    }

    func cancelRestoreReview() {
        pendingRestore = nil
        pendingAndroidSource = nil
    }

    private func finishPreflight(_ result: Result<PreparedBackup, Error>) {
        isImporting = false
        guard isActiveProfile else { return }
        switch result {
        case .success(.native(let pending)):
            pendingRestore = pending
        case .success(.androidSource(let request)):
            pendingAndroidSource = request
        case .success(.refused(let message)):
            importRefusal = message
        case .success(.android(let preview, let timeZoneId, let receipts, let omitted)):
            guard let snapshot = preview.snapshot else {
                importRefusal = preview.error ?? BackupReader.Refusal.unreadable.message
                return
            }
            let date = preview.madeAtEpochMillis.map { Date(epochMillis: $0.int64Value) }
            pendingRestore = PendingRestore(
                snapshot: snapshot, madeOn: date, androidPreview: preview, androidTimeZoneId: timeZoneId,
                destinationProfileName: destinationProfileName, receipts: receipts, omittedReceiptCount: omitted
            )
        case .success(.locked(let data)):
            encryptedBackup = data
            needsPassphrase = true
        case .failure(let error):
            importRefusal = (error as? AndroidBackupReader.Failure)?.message
                ?? (error as? BackupReader.Refusal)?.message
                ?? BackupReader.Refusal.unreadable.message
        }
    }

    /// Commits only after the user has seen the preview. Each operation writes atomically.
    @discardableResult
    func confirmRestore() -> Task<Void, Never> {
        guard let pending = pendingRestore, !isImporting, isActiveProfile else { return Task {} }
        pendingRestore = nil
        isImporting = true
        return Task {
            await commit(pending)
            isImporting = false
        }
    }

    private func commit(_ pending: PendingRestore) async {
        guard isActiveProfile else { return }
        let snapshot = pending.snapshot
        let facade = facade
        if let preview = pending.androidPreview {
            let positions = pending.receipts.map { KotlinInt(value: Int32($0.transactionIndex)) }
            let result = await Task.detached(priority: .userInitiated) {
                facade.mergeAndroidBackupWithReceipts(snapshot: snapshot, receiptPositions: positions)
            }.value
            guard facade.isCurrentProfileScope else { return }
            await finishAndroidMerge(preview, result: result, receipts: pending.receipts, omitted: pending.omittedReceiptCount)
            return
        }
        let previousReceiptIDs = await receiptStore.storedIDs()
        let result = await Task.detached(priority: .userInitiated) {
            facade.restoreBackup(snapshot: snapshot)
        }.value
        guard facade.isCurrentProfileScope else { return }
        if let error = result.error {
            statusMessage = "Restore failed, nothing was changed: \(error)"
            return
        }
        SavedTransactionNotificationTargets.clear(profileID: facade.profileId)
        BillReminderTargets.clear(profileID: facade.profileId)
        let failedReceipts = await receiptStore.restore(
            pending.receipts, transactionIDs: result.transactionIds.map(\.int64Value), removing: previousReceiptIDs,
            scopeIsAvailable: { facade.isCurrentProfileScope }
        )
        guard facade.isCurrentProfileScope else { return }
        if isActiveProfile { AppColors.reloadCategoryColors() }
        if snapshot.extras?.merchantAliases != nil {
            await MerchantAliasStore.forProfile(facade.profileId).reloadAfterRestore()
        }
        guard facade.isCurrentProfileScope else { return }
        pending.preferences?.apply(profileId: facade.profileId, applyDevicePreferences: isActiveProfile)
        let note = failedReceipts > 0 ? ". Couldn't restore or remove \(PendingRestore.count(failedReceipts, "receipt"))" : ""
        statusMessage = "Restored \(pending.summary)\(note)"
    }

    private func finishAndroidMerge(
        _ preview: SharedAndroidBackupPreview, result: SharedBackupMergeResult, receipts: [ReceiptArchiveItem], omitted: Int
    ) async {
        if let error = result.error {
            statusMessage = error
            return
        }
        if isActiveProfile { AppColors.reloadCategoryColors() }
        if result.merchantAliases > 0 { await MerchantAliasStore.forProfile(facade.profileId).reloadAfterRestore() }
        guard facade.isCurrentProfileScope else { return }
        if let imported = preview.taughtTemplates {
            let profileId = facade.profileId
            let here = TaughtBankSmsPreferences.raw(profileId: profileId)
            TaughtBankSmsPreferences.write(TaughtBankSms.shared.addFromAndroid(local: here, android: imported), profileId: profileId)
        }
        let added = [
            result.transactions, result.categories, result.accounts, result.budgets, result.goals,
            result.loans, result.trips, result.subscriptions, result.cards, result.recurringTemplates, result.merchantAliases,
            result.billShares, result.merchantMappings, result.rules, result.manualExchangeRates,
        ].reduce(0) { $0 + Int($1) }
        let skipped = Int(preview.skippedRows) + preview.unsupportedSections.values.reduce(0) { $0 + $1.intValue } + Int(result.skippedRows)
        var summary = "Added \(added). Already present: \(result.existingRows). Skipped: \(skipped)."
        if preview.snapshot?.extras?.rules?.isEmpty == false {
            summary += " " + String(localized: "Smart rules added: \(result.rules).")
        }
        if result.unlinkedMovements > 0 {
            summary += " Kept \(result.unlinkedMovements) goal or loan movements without a transaction link."
        }
        if !receipts.isEmpty || omitted > 0 {
            let ids = Dictionary(uniqueKeysWithValues: result.receiptTransactions.map { (Int($0.transactionIndex), $0.transactionId) })
            let facade = facade
            let saved = await receiptStore.merge(receipts, transactionIDs: ids, scopeIsAvailable: { facade.isCurrentProfileScope })
            guard facade.isCurrentProfileScope else { return }
            summary += " Receipts added: \(saved.added). Kept existing: \(saved.existing). Skipped: \(saved.skipped + omitted)."
        }
        statusMessage = summary
    }

    // MARK: - Helpers

    private func presentShareSheet(fileURL: URL, from viewController: UIViewController?) {
        let vc = viewController ?? topViewController()
        let directory = fileURL.deletingLastPathComponent()
        guard let vc else {
            try? FileManager.default.removeItem(at: directory)
            return
        }

        let activityVC = UIActivityViewController(
            activityItems: [fileURL],
            applicationActivities: nil
        )
        activityVC.completionWithItemsHandler = { _, _, _, _ in
            try? FileManager.default.removeItem(at: directory)
        }
        if let popover = activityVC.popoverPresentationController {
            popover.sourceView = vc.view
            popover.sourceRect = CGRect(x: vc.view.bounds.midX, y: vc.view.bounds.midY, width: 0, height: 0)
            popover.permittedArrowDirections = []
        }
        vc.present(activityVC, animated: true)
    }

    private func topViewController() -> UIViewController? {
        guard let scene = UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene })
            .first,
              let root = scene.windows.first(where: { $0.isKeyWindow })?.rootViewController
        else { return nil }

        var top = root
        while let presented = top.presentedViewController {
            top = presented
        }
        return top
    }
}

// MARK: - Backup Data Models

/// Sorts a picked file into an iOS backup this build can restore, or a reason to refuse it,
/// before anything is decoded into the database. Android backups (plain JSON with a `_format`
/// header, or `PWENC`-encrypted) and backups from a newer iOS build all decode as a generic
/// error, or worse, as a partial import that silently drops sections this build doesn't know.
enum BackupReader {
    enum Refusal: Error, Equatable {
        case encryptedAndroid
        case android
        case newerVersion(Int)
        case amountTooLarge
        case invalidReceipts
        case unsupportedBudgetBuckets
        case unreadable

        var message: String {
            switch self {
            case .encryptedAndroid:
                return "This encrypted backup requires a passphrase. Nothing was imported."
            case .android:
                return "This is a PennyWise backup from Android. Nothing was imported."
            case .newerVersion:
                return "This backup was made by a newer version of PennyWise. "
                    + "Update the app, then import it again. Nothing was imported."
            case .amountTooLarge:
                return "An amount in this backup is too large to restore. Nothing was imported."
            case .invalidReceipts:
                return "This backup has an invalid or oversized receipt attachment. Nothing was imported."
            case .unsupportedBudgetBuckets:
                return String(localized: "This backup contains a transaction-type budget bucket this app cannot restore. Nothing was imported.")
            case .unreadable:
                return "This file isn't a PennyWise backup, or it's damaged. Nothing was imported."
            }
        }
    }

    /// First bytes of an Android encrypted backup (`BackupCrypto.MAGIC`).
    private static let encryptedMagic = Data("PWENC".utf8)
    /// Android's `_format` is "PennyWise Backup v1.x"; iOS backups never carry the key.
    private static let androidFormatPrefix = "PennyWise Backup"

    /// Only the keys that say which format the file is, so the check reads nothing else.
    private struct Header: Decodable {
        let format: String?
        let version: Int?
        let exportDate: String?

        enum CodingKeys: String, CodingKey {
            case format = "_format"
            case version
            case exportDate
        }
    }

    static func read(_ data: Data) -> Result<BackupPayload, Refusal> {
        if data.starts(with: encryptedMagic) { return .failure(.encryptedAndroid) }
        let decoder = JSONDecoder()
        guard let header = try? decoder.decode(Header.self, from: data) else { return .failure(.unreadable) }
        if let format = header.format {
            return .failure(format.hasPrefix(androidFormatPrefix) ? .android : .unreadable)
        }
        // Every iOS backup carries both; another app's JSON with a `version` key is not one.
        guard let version = header.version, version >= 1, header.exportDate != nil else { return .failure(.unreadable) }
        // A newer build may have added sections this one would silently skip.
        guard version <= BackupPayload.currentVersion else { return .failure(.newerVersion(version)) }
        guard let payload = try? decoder.decode(BackupPayload.self, from: data) else { return .failure(.unreadable) }
        if let issue = payload.budgetBucketProblem { return .failure(issue) }
        if payload.version >= 22, payload.extras?.validManualExchangeRates == false { return .failure(.unreadable) }
        if payload.version >= 14, !CategoryBackup.validParents(in: payload.categories) { return .failure(.unreadable) }
        if payload.version >= 16, payload.extras?.validAccountCaptureAliases(in: payload.accounts) == false {
            return .failure(.unreadable)
        }
        do {
            try TransactionReceiptStore.validateArchive(payload.receipts ?? [], transactionCount: payload.transactions.count)
        } catch {
            return .failure(.invalidReceipts)
        }
        return .success(payload)
    }
}

struct NativeBackupPreferences: Codable, Sendable {
    let displayCurrency: String?
    let convertsTotals: Bool?
    let theme: String?
    let accent: String?
    let amoled: Bool?
    let hidesAmounts: Bool?
    let homeSections: String?
    let ignoredBankAccounts: Set<BankMessagePreferences.Account>?
    var categoryIcons: [String: String]? = nil
    var taughtBankMessages: String? = nil
    var homeAccounts: HomeAccountPreferences? = nil

    @MainActor static func capture(
        profileId: String = PennyWiseSharedFacade.companion.shared.profileId,
        defaults: UserDefaults = .standard
    ) -> Self {
        let ignoredKey = LocalProfilePreferences.key(BankMessagePreferences.storageKey, profileId: profileId)
        return Self(
            displayCurrency: CurrencyManager.shared.displayCurrency,
            convertsTotals: CurrencyManager.shared.convertsTotals,
            theme: ThemeManager.shared.themeMode,
            accent: ThemeManager.shared.accentColorKey,
            amoled: ThemeManager.shared.isAmoledDark,
            hidesAmounts: defaults.bool(forKey: AmountPrivacy.storageKey),
            homeSections: defaults.string(forKey: HomeSectionOrder.storageKey) ?? "",
            ignoredBankAccounts: BankMessagePreferences.entries(in: defaults.data(forKey: ignoredKey) ?? Data()),
            categoryIcons: CategoryIconPreferences.read(defaults: defaults, profileId: profileId),
            taughtBankMessages: TaughtBankSms.shared.validatedCatalog(raw: TaughtBankSmsPreferences.raw(profileId: profileId, defaults: defaults)),
            homeAccounts: HomeAccountPreferences.read(profileId: profileId, defaults: defaults)
        )
    }

    @MainActor func apply(
        profileId: String = PennyWiseSharedFacade.companion.shared.profileId,
        defaults: UserDefaults = .standard,
        applyDevicePreferences: Bool = true
    ) {
        if applyDevicePreferences {
            if let displayCurrency, CurrencyFormatter.knownCodes.contains(displayCurrency) {
                CurrencyManager.shared.displayCurrency = displayCurrency
            }
            if let convertsTotals { CurrencyManager.shared.convertsTotals = convertsTotals }
            if let theme, ["system", "light", "dark"].contains(theme) { ThemeManager.shared.themeMode = theme }
            if let accent, AccentColorOption.all.contains(where: { $0.key == accent }) { ThemeManager.shared.accentColorKey = accent }
            if let amoled { ThemeManager.shared.isAmoledDark = amoled }
            if let hidesAmounts { defaults.set(hidesAmounts, forKey: AmountPrivacy.storageKey) }
            if let homeSections, homeSections.utf8.count <= 1_024 {
                defaults.set(homeSections, forKey: HomeSectionOrder.storageKey)
            }
        }
        if let ignoredBankAccounts, ignoredBankAccounts.count <= 1_000 {
            let accounts = ignoredBankAccounts.filter { !$0.bank.isEmpty && !$0.last4.isEmpty &&
                $0.bank.utf8.count <= 200 && $0.last4.utf8.count <= 20
            }
            let key = LocalProfilePreferences.key(BankMessagePreferences.storageKey, profileId: profileId)
            if let encoded = try? JSONEncoder().encode(accounts) { defaults.set(encoded, forKey: key) }
        }
        if let categoryIcons, categoryIcons.count <= 2_000 {
            CategoryIconPreferences.write(categoryIcons, defaults: defaults, profileId: profileId)
            if profileId == PennyWiseSharedFacade.companion.shared.profileId { CategoryIconStore.shared.reload() }
        }
        if let taughtBankMessages, taughtBankMessages.utf8.count <= 512 * 1024 {
            TaughtBankSmsPreferences.write(
                TaughtBankSms.shared.validatedCatalog(raw: taughtBankMessages), profileId: profileId, defaults: defaults
            )
        }
        if let homeAccounts {
            HomeAccountPreferences.write(homeAccounts, profileId: profileId, defaults: defaults)
        }
    }
}

struct BackupPayload: Codable {
    /// The newest format this build writes and reads. Bump it with every new section, and
    /// teach `BackupReader` that version in the same change. Add the section as an optional
    /// property, so the older versions this build still reads keep decoding.
    /// v3: a transaction can be a refund or left out of the figures. An older build would
    /// drop both and count a refund as income, so it is told to update instead.
    /// v4: a transaction can be split across categories. An older build would drop the parts
    /// and count the whole amount in one category.
    /// v5: a transfer between the user's accounts is two linked rows. An older build would drop
    /// the link, so neither row would move its account any more.
    /// v6: savings goals and their contributions. An older build would drop them.
    /// v7: loans and their payments. An older build would drop them.
    /// v8: a transaction's tags. An older build would drop them.
    /// v9: trips, and which trip each transaction is in. An older build would drop them.
    /// v10: whether an expense is waiting to be paid back, or was. An older build would drop it.
    /// v11: subscriptions, rules and cards are included in a full iPhone backup.
    /// v12: recurring templates, full balance history, repeating budget settings, receipts and local preferences.
    /// v13: transaction links for savings contributions and loan repayments, plus merchant display aliases.
    /// v14: one-level category hierarchy, automatic trip assignment and exclusions.
    /// v15: person-level bill shares, archived loans and credit card statement settings.
    /// v16: account capture routes and subscription billing settings.
    /// v17: card available credit observations from bank messages.
    /// v18: income and expense subscription schedules.
    /// v20: card statement payment links and their ledger sources.
    /// v21: explicit transaction-type budget buckets.
    /// v22: exact manual exchange rates.
    static let currentVersion = 22

    let version: Int
    let exportDate: String
    let transactions: [TransactionBackup]
    let categories: [CategoryBackup]
    let budgets: [BudgetBackup]
    let accounts: [AccountBackup]
    /// Savings goals with their contributions (v6). Absent in older files, which then leave the
    /// goals on this iPhone as they are; an empty list replaces them with none.
    let goals: [GoalBackup]?
    /// Money lent or borrowed with its payments (v7). Absent in older files, which then leave the
    /// loans on this iPhone as they are; an empty list replaces them with none.
    let loans: [LoanBackup]?
    /// Trips (v9); each transaction names the one it is in. Absent in older files, which then
    /// leave the trips on this iPhone (with no transactions); an empty list replaces them with none.
    let trips: [TripBackup]?
    let extras: BackupExtras?
    /// Optional, base64-encoded files. Indexes refer to the transactions in this file.
    let receipts: [ReceiptArchiveItem]?
    let omittedReceiptCount: Int?
    let preferences: NativeBackupPreferences?

    /// A backed-up amount in today's minor units. v1 held every amount as value × 100; v2 holds
    /// 3-decimal currencies (JOD, KWD…) as value × 1000 (shared MinorUnits), so a v1 amount in
    /// one is × 10. Nil when that would overflow, and then the whole file is refused.
    static func minorUnits(_ amount: Int64, currency: String, version: Int) -> Int64? {
        guard version == 1 else { return amount }
        let (scaled, overflow) = amount.multipliedReportingOverflow(by: MinorUnits.shared.factor(currency: currency) / 100)
        return overflow ? nil : scaled
    }

    init(
        exporting snapshot: SharedBackupSnapshot, exportDate: Date, receipts: [ReceiptArchiveItem]? = nil,
        omittedReceiptCount: Int? = nil, preferences: NativeBackupPreferences? = nil
    ) {
        version = Self.currentVersion
        self.exportDate = ISO8601DateFormatter().string(from: exportDate)
        transactions = snapshot.transactions.map(TransactionBackup.init)
        categories = snapshot.categories.map(CategoryBackup.init)
        budgets = snapshot.budgets.map(BudgetBackup.init)
        accounts = snapshot.accounts.map(AccountBackup.init)
        goals = (snapshot.goals ?? []).map(GoalBackup.init)
        loans = (snapshot.loans ?? []).map(LoanBackup.init)
        trips = (snapshot.trips ?? []).map(TripBackup.init)
        extras = snapshot.extras.map(BackupExtras.init)
        self.receipts = receipts
        self.omittedReceiptCount = omittedReceiptCount
        self.preferences = preferences
    }

    var budgetBucketProblem: BackupReader.Refusal? {
        for budget in budgets {
            let typed = budget.categoryBreakdowns.filter { $0.matchType != nil }
            if !typed.isEmpty, version < 21 || typed.contains(where: { $0.matchType != "INVESTMENT" }) {
                return .unsupportedBudgetBuckets
            }
            if version >= 21, !budget.validBuckets {
                return .unreadable
            }
        }
        return nil
    }

    /// Every row in today's units, ready to restore, or a refusal if any row can't be converted:
    /// a restore writes the whole file or nothing. Files written before budgets and accounts
    /// carried dates get this month (device calendar) and `now`.
    func snapshot(now: Date = Date(), calendar: Calendar = .current) -> Result<SharedBackupSnapshot, BackupReader.Refusal> {
        if let issue = budgetBucketProblem { return .failure(issue) }
        if version >= 22, extras?.validManualExchangeRates == false { return .failure(.unreadable) }
        if version >= 13, extras?.validMerchantAliases == false { return .failure(.unreadable) }
        if version >= 15, extras?.validCardStatements == false { return .failure(.unreadable) }
        if version >= 17, extras?.validReportedCardCredit == false { return .failure(.unreadable) }
        if version >= 18, extras?.validSubscriptionDirections == false { return .failure(.unreadable) }
        let minor = { (amount: Int64, currency: String) in
            Self.minorUnits(amount, currency: currency, version: version)
        }
        let nowMillis = Int64(now.timeIntervalSince1970 * 1000)
        guard let month = calendar.dateInterval(of: .month, for: now) else { return .failure(.unreadable) }
        let thisMonth = (Int64(month.start.timeIntervalSince1970 * 1000), Int64(month.end.timeIntervalSince1970 * 1000))

        var restoredBudgets: [SharedBackupBudget] = []
        for bud in budgets {
            guard let limit = minor(bud.limitMinor, bud.currency) else { return .failure(.amountTooLarge) }
            var limits: [SharedBackupBudgetCategory] = []
            for cb in bud.categoryBreakdowns {
                guard let catLimit = minor(cb.limitMinor, bud.currency) else { return .failure(.amountTooLarge) }
                limits.append(SharedBackupBudgetCategory(categoryName: cb.categoryName, limitMinor: catLimit, matchType: cb.matchType))
            }
            let window: (Int64, Int64)
            if let start = bud.startEpochMillis, let end = bud.endEpochMillis, BudgetBackup.isPeriod(start: start, end: end) {
                window = (start, end)
            } else {
                window = thisMonth
            }
            restoredBudgets.append(SharedBackupBudget(
                name: bud.name, limitMinor: limit, periodType: bud.periodType, groupType: bud.groupType,
                currency: bud.currency, isActive: bud.isActive,
                startEpochMillis: window.0, endEpochMillis: window.1, categoryLimits: limits,
                repeatAnchor: bud.repeatAnchor.map { KotlinInt(value: $0) },
                rolloverSinceEpochMillis: bud.rolloverSinceEpochMillis.map { KotlinLong(value: $0) },
                weekendRegion: bud.weekendRegion ?? ""
            ))
        }

        var restoredAccounts: [SharedBackupAccount] = []
        for acc in accounts {
            guard let balance = minor(acc.balanceMinor, acc.currency) else { return .failure(.amountTooLarge) }
            var opening: KotlinLong?
            if let raw = acc.openingBalanceMinor {
                guard let converted = minor(raw, acc.currency) else { return .failure(.amountTooLarge) }
                opening = KotlinLong(value: converted)
            }
            // No type is a stored state of its own (an SMS-reported card has none), not Savings.
            let type = acc.accountType
            let threshold = version >= 19 ? acc.lowBalanceThresholdMinor : nil
            if let threshold, threshold < 0 || acc.isCreditCard || ["CREDIT", "LOAN"].contains(type?.uppercased() ?? "") {
                return .failure(.unreadable)
            }
            restoredAccounts.append(SharedBackupAccount(
                bankName: acc.bankName, accountLast4: acc.accountLast4, balanceMinor: balance,
                currency: acc.currency, accountType: type, isCreditCard: acc.isCreditCard,
                updatedAtEpochMillis: acc.lastUpdatedEpochMillis ?? nowMillis,
                openingBalanceMinor: opening,
                lowBalanceThresholdMinor: threshold.map { KotlinLong(value: $0) }
            ))
        }

        var restoredTransactions: [SharedBackupTransaction] = []
        for tx in transactions {
            // The app stores no negative amounts (the sign is the type); one is a damaged file. A bank
            // SMS can read as zero and is stored as it is, so zero restores.
            guard tx.amountMinor >= 0 else { return .failure(.unreadable) }
            guard let amount = minor(tx.amountMinor, tx.currency) else { return .failure(.amountTooLarge) }
            var balanceAfter: KotlinLong?
            if let raw = tx.balanceAfterMinor {
                guard let converted = minor(raw, tx.currency) else { return .failure(.amountTooLarge) }
                balanceAfter = KotlinLong(value: converted)
            }
            // Parts are in the row's currency. Whether they add up to it is checked on restore,
            // which refuses the whole file if one doesn't.
            var splits: [SharedTransactionSplit] = []
            for part in tx.splits ?? [] {
                guard part.amountMinor > 0 else { return .failure(.unreadable) }
                guard let partAmount = minor(part.amountMinor, tx.currency) else { return .failure(.amountTooLarge) }
                splits.append(SharedTransactionSplit(category: part.category, amountMinor: partAmount))
            }
            restoredTransactions.append(SharedBackupTransaction(
                merchantName: tx.merchantName, category: tx.category, amountMinor: amount,
                currency: tx.currency, transactionType: tx.transactionType,
                occurredAtEpochMillis: tx.occurredAtEpochMillis, note: tx.note,
                bankName: tx.bankName, accountLast4: tx.accountLast4,
                transactionHash: tx.transactionHash, reference: tx.reference, balanceAfterMinor: balanceAfter,
                isRefund: tx.isRefund ?? false, excludedFromAnalytics: tx.excludedFromAnalytics ?? false,
                splits: splits,
                // Whether both sides are there is checked on restore, which refuses the file if not.
                transferPairId: tx.transferPairId, isTransferIn: tx.isTransferIn ?? false,
                // Normalized on restore, each tag once per row.
                tags: tx.tags ?? [],
                // Whether the file has that trip is checked on restore, which refuses the file if not.
                tripUid: tx.tripUid,
                // Kept only on money out, and only when it is a status this build knows.
                reimbursementStatus: tx.reimbursementStatus, ruleLocalTimestamp: tx.ruleLocalTimestamp
            ))
        }

        var restoredGoals: [SharedBackupGoal]?
        if let goals {
            var converted: [SharedBackupGoal] = []
            for goal in goals {
                guard let target = minor(goal.targetMinor, goal.currency),
                      let already = minor(goal.alreadySavedMinor, goal.currency) else { return .failure(.amountTooLarge) }
                var contributions: [SharedBackupGoalContribution] = []
                for c in goal.contributions {
                    // Each is in the goal's currency. Whether the goal still adds up is checked on restore.
                    guard let amount = minor(c.amountMinor, goal.currency) else { return .failure(.amountTooLarge) }
                    if let index = c.sourceTransactionIndex, !restoredTransactions.indices.contains(Int(index)) {
                        return .failure(.unreadable)
                    }
                    contributions.append(SharedBackupGoalContribution(
                        uid: c.uid, amountMinor: amount, occurredAtEpochMillis: c.occurredAtEpochMillis, note: c.note,
                        sourceTransactionIndex: c.sourceTransactionIndex.map { KotlinInt(value: $0) }
                    ))
                }
                converted.append(SharedBackupGoal(
                    uid: goal.uid, name: goal.name, targetMinor: target, currency: goal.currency,
                    alreadySavedMinor: already, dueEpochMillis: goal.dueEpochMillis.map { KotlinLong(value: $0) },
                    isArchived: goal.isArchived, createdAtEpochMillis: goal.createdAtEpochMillis ?? nowMillis,
                    contributions: contributions
                ))
            }
            restoredGoals = converted
        }

        var restoredLoans: [SharedBackupLoan]?
        if let loans {
            var converted: [SharedBackupLoan] = []
            for loan in loans {
                guard let amount = minor(loan.amountMinor, loan.currency) else { return .failure(.amountTooLarge) }
                var payments: [SharedBackupLoanPayment] = []
                for p in loan.payments {
                    // Each is in the loan's currency. Whether the loan still adds up is checked on restore.
                    guard let paid = minor(p.amountMinor, loan.currency) else { return .failure(.amountTooLarge) }
                    if let index = p.sourceTransactionIndex, !restoredTransactions.indices.contains(Int(index)) {
                        return .failure(.unreadable)
                    }
                    payments.append(SharedBackupLoanPayment(
                        uid: p.uid, amountMinor: paid, occurredAtEpochMillis: p.occurredAtEpochMillis, note: p.note,
                        sourceTransactionIndex: p.sourceTransactionIndex.map { KotlinInt(value: $0) }
                    ))
                }
                converted.append(SharedBackupLoan(
                    uid: loan.uid, personName: loan.personName, direction: loan.direction, amountMinor: amount,
                    currency: loan.currency, note: loan.note, occurredAtEpochMillis: loan.occurredAtEpochMillis,
                    createdAtEpochMillis: loan.createdAtEpochMillis ?? nowMillis, payments: payments,
                    isArchived: version >= 15 && loan.isArchived == true
                ))
            }
            restoredLoans = converted
        }

        if version >= 15, extras?.billShares?.contains(where: { share in
            share.sourceTransactionIndex.map { !restoredTransactions.indices.contains(Int($0)) } ?? false
        }) == true {
            return .failure(.unreadable)
        }

        let restored = SharedBackupSnapshot(
            categories: categories.map {
                SharedBackupCategory(
                    name: $0.name, colorHex: $0.colorHex, isIncome: $0.isIncome,
                    isSystem: $0.isSystem, displayOrder: $0.displayOrder, parentName: version >= 14 ? $0.parentName : nil
                )
            },
            accounts: restoredAccounts,
            budgets: restoredBudgets,
            transactions: restoredTransactions,
            goals: restoredGoals,
            loans: restoredLoans,
            trips: trips?.map {
                SharedBackupTrip(
                    uid: $0.uid, name: $0.name, note: $0.note,
                    startEpochMillis: $0.startEpochMillis.map { KotlinLong(value: $0) },
                    endEpochMillis: $0.endEpochMillis.map { KotlinLong(value: $0) },
                    createdAtEpochMillis: $0.createdAtEpochMillis ?? nowMillis,
                    automaticAssignment: version >= 14 && $0.automaticAssignment == true,
                    exclusions: version >= 14 ? ($0.exclusions ?? []).map(\.row) : []
                )
            },
            extras: version >= 11 ? extras?.snapshot(version: version, nowEpochMillis: nowMillis) : nil
        )
        guard restored.hasValidRuleLocalTimestamps(), restored.hasValidCardStatementPayments(),
              restored.hasValidMerchantMappings() else { return .failure(.unreadable) }
        return .success(restored)
    }
}

struct BackupExtras: Codable {
    let subscriptions: [SubscriptionBackup]?
    let rules: [RuleBackup]?
    let cards: [CardBackup]?
    let recurringTemplates: [RecurringTemplateBackup]?
    let merchantAliases: [MerchantAliasBackup]?
    let billShares: [BillShareBackup]?
    let accountCaptureAliases: [AccountCaptureAliasBackup]?
    let cardStatementPayments: [CardStatementPaymentBackup]?
    let merchantMappings: [MerchantMappingBackup]?
    let manualExchangeRates: [ManualExchangeRateBackup]?

    init(_ extras: SharedBackupExtras) {
        subscriptions = extras.subscriptions?.map(SubscriptionBackup.init)
        rules = extras.rules?.map(RuleBackup.init)
        cards = extras.cards?.map(CardBackup.init)
        recurringTemplates = extras.recurringTemplates?.map(RecurringTemplateBackup.init)
        merchantAliases = extras.merchantAliases?.map(MerchantAliasBackup.init)
        billShares = extras.billShares?.map(BillShareBackup.init)
        accountCaptureAliases = extras.accountCaptureAliases?.map(AccountCaptureAliasBackup.init)
        cardStatementPayments = extras.cardStatementPayments?.map(CardStatementPaymentBackup.init)
        merchantMappings = extras.merchantMappings?.map(MerchantMappingBackup.init)
        manualExchangeRates = extras.manualExchangeRates?.map(ManualExchangeRateBackup.init)
    }

    var validManualExchangeRates: Bool {
        let rows = manualExchangeRates ?? []
        let pairs = Set(rows.map { "\($0.fromCurrency):\($0.toCurrency)" })
        return pairs.count == rows.count && rows.allSatisfy { $0.row.isValid() }
    }

    var validMerchantAliases: Bool {
        let aliases = merchantAliases ?? []
        let normalized = aliases.compactMap(\.row)
        let keys = Set(normalized.map { Data($0.merchantKey.utf8) })
        return normalized.count == aliases.count && keys.count == aliases.count
    }

    var validCardStatements: Bool {
        cards?.allSatisfy { card in
            let settings = card.settings(version: 15)
            return settings.problem() == nil && (card.cardType == "CREDIT" || !settings.hasSettings)
        } ?? true
    }

    var validReportedCardCredit: Bool {
        cards?.allSatisfy { card in
            if card.reportedAvailableCreditMinor == nil && card.reportedAvailableCreditAtEpochMillis == nil { return true }
            return card.row(version: 17).reportedCredit != nil
        } ?? true
    }

    var validSubscriptionDirections: Bool {
        subscriptions?.allSatisfy { row in
            switch row.direction ?? "EXPENSE" {
            case "EXPENSE": true
            case "INCOME": row.automaticallyMatch != true
            default: false
            }
        } ?? true
    }

    func validAccountCaptureAliases(in accounts: [AccountBackup]) -> Bool {
        AccountCaptureAliasBackup.valid(
            accountCaptureAliases ?? [], accounts: accounts, cards: cards ?? []
        )
    }

    func snapshot(version: Int, nowEpochMillis: Int64) -> SharedBackupExtras {
        SharedBackupExtras(
            subscriptions: subscriptions?.map { $0.row(version: version) },
            rules: rules?.map(\.row),
            cards: cards?.map { $0.row(version: version, creditThrough: nowEpochMillis) },
            recurringTemplates: recurringTemplates?.map(\.row),
            merchantAliases: version >= 13 ? merchantAliases?.compactMap(\.row) : nil,
            billShares: version >= 15 ? billShares?.map(\.row) : nil,
            accountCaptureAliases: version >= 16 ? accountCaptureAliases?.map(\.row) : nil,
            cardStatementPayments: version >= 20 ? cardStatementPayments?.map(\.row) : nil,
            merchantMappings: version >= 20 ? merchantMappings?.map(\.row) : nil,
            manualExchangeRates: version >= 22 ? manualExchangeRates?.map(\.row) : nil
        )
    }
}

struct ManualExchangeRateBackup: Codable {
    let fromCurrency: String
    let toCurrency: String
    let rateMicros: Int64
    let updatedAtEpochMillis: Int64
    let expiresAtEpochMillis: Int64

    init(_ rate: SharedBackupManualExchangeRate) {
        fromCurrency = rate.fromCurrency
        toCurrency = rate.toCurrency
        rateMicros = rate.rateMicros
        updatedAtEpochMillis = rate.updatedAtEpochMillis
        expiresAtEpochMillis = rate.expiresAtEpochMillis
    }

    var row: SharedBackupManualExchangeRate {
        SharedBackupManualExchangeRate(
            fromCurrency: fromCurrency, toCurrency: toCurrency, rateMicros: rateMicros,
            updatedAtEpochMillis: updatedAtEpochMillis, expiresAtEpochMillis: expiresAtEpochMillis
        )
    }
}

struct CardStatementPaymentBackup: Codable {
    let cardBankName: String
    let cardLast4: String
    let currency: String
    let statementDateEpochMillis: Int64
    let amountMinor: Int64
    let sourceTransactionIndex: Int32
    let counterpartTransactionIndex: Int32?

    init(_ payment: SharedBackupCardStatementPayment) {
        cardBankName = payment.cardBankName
        cardLast4 = payment.cardLast4
        currency = payment.currency
        statementDateEpochMillis = payment.statementDateEpochMillis
        amountMinor = payment.amountMinor
        sourceTransactionIndex = payment.sourceTransactionIndex
        counterpartTransactionIndex = payment.counterpartTransactionIndex?.int32Value
    }

    var row: SharedBackupCardStatementPayment {
        SharedBackupCardStatementPayment(
            cardBankName: cardBankName, cardLast4: cardLast4, currency: currency,
            statementDateEpochMillis: statementDateEpochMillis, amountMinor: amountMinor,
            sourceTransactionIndex: sourceTransactionIndex,
            counterpartTransactionIndex: counterpartTransactionIndex.map { KotlinInt(value: $0) }
        )
    }
}

struct AccountCaptureAliasBackup: Codable {
    let sourceBank: String
    let sourceLast4: String
    let currency: String
    let targetBank: String
    let targetLast4: String

    init(_ alias: SharedAccountCaptureAliasEntity) {
        sourceBank = alias.sourceBank
        sourceLast4 = alias.sourceLast4
        currency = alias.currency
        targetBank = alias.targetBank
        targetLast4 = alias.targetLast4
    }

    var row: SharedAccountCaptureAliasEntity {
        SharedAccountCaptureAliasEntity(
            sourceBank: sourceBank, sourceLast4: sourceLast4, currency: currency,
            targetBank: targetBank, targetLast4: targetLast4
        )
    }

    static func valid(_ aliases: [Self], accounts: [AccountBackup], cards: [CardBackup]) -> Bool {
        struct Key: Hashable {
            let bank: String
            let suffix: String
        }
        func canonical(_ bank: String) -> String { bank.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }

        var latest: [Key: AccountBackup] = [:]
        var liveSources = Set(cards.map { Key(bank: canonical($0.bankName), suffix: $0.cardLast4) })
        for account in accounts {
            let key = Key(bank: account.bankName, suffix: account.accountLast4)
            liveSources.insert(Key(bank: canonical(account.bankName), suffix: account.accountLast4))
            if latest[key] == nil || (account.lastUpdatedEpochMillis ?? 0) >= (latest[key]?.lastUpdatedEpochMillis ?? 0) {
                latest[key] = account
            }
        }
        var seen: [Key: Set<String>] = [:]
        return aliases.allSatisfy { alias in
            let source = Key(bank: alias.sourceBank, suffix: alias.sourceLast4)
            let target = Key(bank: alias.targetBank, suffix: alias.targetLast4)
            guard alias.row.isWellFormed(), !liveSources.contains(source), let account = latest[target],
                  !account.isCreditCard, account.currency.uppercased() == alias.currency else { return false }
            return seen[source, default: []].insert(alias.currency).inserted
        }
    }
}

struct BillShareBackup: Codable {
    let uid: String
    let loanUid: String
    let amountMinor: Int64
    let currency: String
    let occurredAtEpochMillis: Int64
    let sourceTransactionIndex: Int32?

    init(_ share: SharedBackupBillShare) {
        uid = share.uid
        loanUid = share.loanUid
        amountMinor = share.amountMinor
        currency = share.currency
        occurredAtEpochMillis = share.occurredAtEpochMillis
        sourceTransactionIndex = share.sourceTransactionIndex?.int32Value
    }

    var row: SharedBackupBillShare {
        SharedBackupBillShare(
            uid: uid, loanUid: loanUid, amountMinor: amountMinor, currency: currency,
            occurredAtEpochMillis: occurredAtEpochMillis,
            sourceTransactionIndex: sourceTransactionIndex.map { KotlinInt(value: $0) }
        )
    }
}

struct MerchantAliasBackup: Codable {
    let merchantName: String
    let alias: String
    let updatedAtEpochMillis: Int64

    init(_ row: SharedMerchantAliasEntity) {
        merchantName = row.merchantName
        alias = row.alias
        updatedAtEpochMillis = row.updatedAtEpochMillis
    }

    var row: SharedMerchantAliasEntity? {
        let key = MerchantAliasNames.shared.key(merchant: merchantName)
        guard !key.isEmpty, let name = MerchantAliasNames.shared.validatedAlias(value: alias) else { return nil }
        return SharedMerchantAliasEntity(merchantKey: key, merchantName: merchantName, alias: name, updatedAtEpochMillis: updatedAtEpochMillis)
    }
}

struct MerchantMappingBackup: Codable {
    let merchantName: String
    let category: String
    let createdAtEpochMillis: Int64
    let updatedAtEpochMillis: Int64

    init(_ row: SharedMerchantMappingEntity) {
        merchantName = row.merchantName
        category = row.category
        createdAtEpochMillis = row.createdAtEpochMillis
        updatedAtEpochMillis = row.updatedAtEpochMillis
    }

    var row: SharedMerchantMappingEntity {
        SharedMerchantMappingEntity(
            merchantName: merchantName, category: category,
            createdAtEpochMillis: createdAtEpochMillis, updatedAtEpochMillis: updatedAtEpochMillis
        )
    }
}

struct RecurringTemplateBackup: Codable {
    let uid: String
    let merchantName: String
    let amountMinor: Int64
    let currency: String
    let category: String
    let transactionType: String
    let cadence: String
    let dayOfMonth: Int32
    let nextDueDate: String
    let bankName: String?
    let accountLast4: String?
    let note: String?
    let isActive: Bool
    let updatedAtEpochMillis: Int64

    init(_ row: SharedRecurringTemplateEntity) {
        uid = row.uid
        merchantName = row.merchantName
        amountMinor = row.amountMinor
        currency = row.currency
        category = row.category
        transactionType = row.transactionType
        cadence = row.cadence
        dayOfMonth = row.dayOfMonth
        nextDueDate = row.nextDueDate
        bankName = row.bankName
        accountLast4 = row.accountLast4
        note = row.note
        isActive = row.isActive
        updatedAtEpochMillis = row.updatedAtEpochMillis
    }

    var row: SharedRecurringTemplateEntity {
        SharedRecurringTemplateEntity(
            uid: uid, merchantName: merchantName, amountMinor: amountMinor, currency: currency,
            category: category, transactionType: transactionType, cadence: cadence,
            dayOfMonth: dayOfMonth, nextDueDate: nextDueDate, bankName: bankName,
            accountLast4: accountLast4, note: note, isActive: isActive, updatedAtEpochMillis: updatedAtEpochMillis
        )
    }
}

struct SubscriptionBackup: Codable {
    let merchantName: String
    let amountMinor: Int64
    let nextPaymentEpochMillis: Int64?
    let state: String
    let bankName: String?
    let umn: String?
    let category: String?
    let currency: String
    let createdAtEpochMillis: Int64
    let updatedAtEpochMillis: Int64
    let billingCadence: String?
    let billingAnchorDay: Int32?
    let automaticallyMatch: Bool?
    let lastPaidAtEpochMillis: Int64?
    let accountLast4: String?
    let direction: String?

    init(_ row: SharedSubscriptionEntity) {
        merchantName = row.merchantName
        amountMinor = row.amountMinor
        nextPaymentEpochMillis = row.nextPaymentEpochMillis?.int64Value
        state = row.state
        bankName = row.bankName
        umn = row.umn
        category = row.category
        currency = row.currency
        createdAtEpochMillis = row.createdAtEpochMillis
        updatedAtEpochMillis = row.updatedAtEpochMillis
        billingCadence = row.billingCadence
        billingAnchorDay = row.billingAnchorDay?.int32Value
        automaticallyMatch = row.automaticallyMatch ? true : nil
        lastPaidAtEpochMillis = row.lastPaidAtEpochMillis?.int64Value
        accountLast4 = row.accountLast4
        direction = row.direction == "EXPENSE" ? nil : row.direction
    }

    func row(version: Int) -> SharedSubscriptionEntity {
        SharedSubscriptionEntity(
            id: 0, merchantName: merchantName, amountMinor: amountMinor,
            nextPaymentEpochMillis: nextPaymentEpochMillis.map { KotlinLong(value: $0) },
            state: state, bankName: bankName, umn: umn, category: category, currency: currency,
            createdAtEpochMillis: createdAtEpochMillis, updatedAtEpochMillis: updatedAtEpochMillis,
            billingCadence: version >= 16 ? billingCadence : nil,
            billingAnchorDay: version >= 16 ? billingAnchorDay.map { KotlinInt(value: $0) } : nil,
            automaticallyMatch: version >= 16 && automaticallyMatch == true,
            lastPaidAtEpochMillis: version >= 16 ? lastPaidAtEpochMillis.map { KotlinLong(value: $0) } : nil,
            accountLast4: version >= 16 ? accountLast4 : nil,
            direction: version >= 18 ? (direction ?? "EXPENSE") : "EXPENSE"
        )
    }
}

struct RuleBackup: Codable {
    let id: String
    let name: String
    let description: String?
    let priority: Int32
    let conditionsJson: String
    let actionsJson: String
    let isActive: Bool
    let isSystemTemplate: Bool
    let createdAtEpochMillis: Int64
    let updatedAtEpochMillis: Int64

    init(_ row: SharedRuleEntity) {
        id = row.id
        name = row.name
        description = row.description_
        priority = row.priority
        conditionsJson = row.conditionsJson
        actionsJson = row.actionsJson
        isActive = row.isActive
        isSystemTemplate = row.isSystemTemplate
        createdAtEpochMillis = row.createdAtEpochMillis
        updatedAtEpochMillis = row.updatedAtEpochMillis
    }

    var row: SharedRuleEntity {
        SharedRuleEntity(
            id: id, name: name, description: description, priority: priority, conditionsJson: conditionsJson,
            actionsJson: actionsJson, isActive: isActive, isSystemTemplate: isSystemTemplate,
            createdAtEpochMillis: createdAtEpochMillis, updatedAtEpochMillis: updatedAtEpochMillis
        )
    }
}

struct CardBackup: Codable {
    let cardLast4: String
    let cardType: String
    let bankName: String
    let accountLast4: String?
    let isActive: Bool
    let lastBalanceMinor: Int64?
    let currency: String
    let createdAtEpochMillis: Int64
    let updatedAtEpochMillis: Int64
    let creditLimitMinor: Int64?
    let statementDay: Int32?
    let dueDay: Int32?
    let statementDateEpochMillis: Int64?
    let statementAmountMinor: Int64?
    let reportedAvailableCreditMinor: Int64?
    let reportedAvailableCreditAtEpochMillis: Int64?

    init(_ row: SharedCardEntity) {
        cardLast4 = row.cardLast4
        cardType = row.cardType
        bankName = row.bankName
        accountLast4 = row.accountLast4
        isActive = row.isActive
        lastBalanceMinor = row.lastBalanceMinor?.int64Value
        currency = row.currency
        createdAtEpochMillis = row.createdAtEpochMillis
        updatedAtEpochMillis = row.updatedAtEpochMillis
        creditLimitMinor = row.creditLimitMinor?.int64Value
        statementDay = row.statementDay?.int32Value
        dueDay = row.dueDay?.int32Value
        statementDateEpochMillis = row.statementDateEpochMillis?.int64Value
        statementAmountMinor = row.statementAmountMinor?.int64Value
        reportedAvailableCreditMinor = row.reportedAvailableCreditMinor?.int64Value
        reportedAvailableCreditAtEpochMillis = row.reportedAvailableCreditAtEpochMillis?.int64Value
    }

    func settings(version: Int) -> CardStatementSettings {
        CardStatementSettings(
            creditLimitMinor: (version >= 15 ? creditLimitMinor : nil).map { KotlinLong(value: $0) },
            statementDay: (version >= 15 ? statementDay : nil).map { KotlinInt(value: $0) },
            dueDay: (version >= 15 ? dueDay : nil).map { KotlinInt(value: $0) },
            statementDateEpochMillis: (version >= 15 ? statementDateEpochMillis : nil).map { KotlinLong(value: $0) },
            statementAmountMinor: (version >= 15 ? statementAmountMinor : nil).map { KotlinLong(value: $0) }
        )
    }

    func row(version: Int, creditThrough: Int64 = .max) -> SharedCardEntity {
        let details = settings(version: version)
        let keepObservation = version >= 17 && (reportedAvailableCreditAtEpochMillis ?? 0) <= creditThrough
        return SharedCardEntity(
            id: 0, cardLast4: cardLast4, cardType: cardType, bankName: bankName, accountLast4: accountLast4,
            isActive: isActive, lastBalanceMinor: lastBalanceMinor.map { KotlinLong(value: $0) }, currency: currency,
            createdAtEpochMillis: createdAtEpochMillis, updatedAtEpochMillis: updatedAtEpochMillis,
            creditLimitMinor: details.creditLimitMinor, statementDay: details.statementDay, dueDay: details.dueDay,
            statementDateEpochMillis: details.statementDateEpochMillis, statementAmountMinor: details.statementAmountMinor,
            reportedAvailableCreditMinor: (keepObservation ? reportedAvailableCreditMinor : nil).map { KotlinLong(value: $0) },
            reportedAvailableCreditAtEpochMillis: (keepObservation ? reportedAvailableCreditAtEpochMillis : nil).map { KotlinLong(value: $0) }
        )
    }
}

struct BackupExtras: Codable {
    let subscriptions: [SubscriptionBackup]?
    let rules: [RuleBackup]?
    let cards: [CardBackup]?

    init(_ extras: SharedBackupExtras) {
        subscriptions = extras.subscriptions?.map(SubscriptionBackup.init)
        rules = extras.rules?.map(RuleBackup.init)
        cards = extras.cards?.map(CardBackup.init)
    }

    var snapshot: SharedBackupExtras {
        SharedBackupExtras(
            subscriptions: subscriptions?.map(\.row),
            rules: rules?.map(\.row),
            cards: cards?.map(\.row)
        )
    }
}

struct SubscriptionBackup: Codable {
    let merchantName: String
    let amountMinor: Int64
    let nextPaymentEpochMillis: Int64?
    let state: String
    let bankName: String?
    let umn: String?
    let category: String?
    let currency: String
    let createdAtEpochMillis: Int64
    let updatedAtEpochMillis: Int64

    init(_ row: SharedSubscriptionEntity) {
        merchantName = row.merchantName
        amountMinor = row.amountMinor
        nextPaymentEpochMillis = row.nextPaymentEpochMillis?.int64Value
        state = row.state
        bankName = row.bankName
        umn = row.umn
        category = row.category
        currency = row.currency
        createdAtEpochMillis = row.createdAtEpochMillis
        updatedAtEpochMillis = row.updatedAtEpochMillis
    }

    var row: SharedSubscriptionEntity {
        SharedSubscriptionEntity(
            id: 0, merchantName: merchantName, amountMinor: amountMinor,
            nextPaymentEpochMillis: nextPaymentEpochMillis.map { KotlinLong(value: $0) },
            state: state, bankName: bankName, umn: umn, category: category, currency: currency,
            createdAtEpochMillis: createdAtEpochMillis, updatedAtEpochMillis: updatedAtEpochMillis
        )
    }
}

struct RuleBackup: Codable {
    let id: String
    let name: String
    let description: String?
    let priority: Int32
    let conditionsJson: String
    let actionsJson: String
    let isActive: Bool
    let isSystemTemplate: Bool
    let createdAtEpochMillis: Int64
    let updatedAtEpochMillis: Int64

    init(_ row: SharedRuleEntity) {
        id = row.id
        name = row.name
        description = row.description_
        priority = row.priority
        conditionsJson = row.conditionsJson
        actionsJson = row.actionsJson
        isActive = row.isActive
        isSystemTemplate = row.isSystemTemplate
        createdAtEpochMillis = row.createdAtEpochMillis
        updatedAtEpochMillis = row.updatedAtEpochMillis
    }

    var row: SharedRuleEntity {
        SharedRuleEntity(
            id: id, name: name, description: description, priority: priority, conditionsJson: conditionsJson,
            actionsJson: actionsJson, isActive: isActive, isSystemTemplate: isSystemTemplate,
            createdAtEpochMillis: createdAtEpochMillis, updatedAtEpochMillis: updatedAtEpochMillis
        )
    }
}

struct CardBackup: Codable {
    let cardLast4: String
    let cardType: String
    let bankName: String
    let accountLast4: String?
    let isActive: Bool
    let lastBalanceMinor: Int64?
    let currency: String
    let createdAtEpochMillis: Int64
    let updatedAtEpochMillis: Int64

    init(_ row: SharedCardEntity) {
        cardLast4 = row.cardLast4
        cardType = row.cardType
        bankName = row.bankName
        accountLast4 = row.accountLast4
        isActive = row.isActive
        lastBalanceMinor = row.lastBalanceMinor?.int64Value
        currency = row.currency
        createdAtEpochMillis = row.createdAtEpochMillis
        updatedAtEpochMillis = row.updatedAtEpochMillis
    }

    var row: SharedCardEntity {
        SharedCardEntity(
            id: 0, cardLast4: cardLast4, cardType: cardType, bankName: bankName, accountLast4: accountLast4,
            isActive: isActive, lastBalanceMinor: lastBalanceMinor.map { KotlinLong(value: $0) }, currency: currency,
            createdAtEpochMillis: createdAtEpochMillis, updatedAtEpochMillis: updatedAtEpochMillis
        )
    }
}

struct TransactionBackup: Codable {
    let merchantName: String
    let category: String
    let amountMinor: Int64
    let currency: String
    let transactionType: String
    let occurredAtEpochMillis: Int64
    let note: String?
    let bankName: String?
    let accountLast4: String?
    /// SMS identity, so a restored SMS row isn't imported again. Absent before this was written.
    let transactionHash: String?
    let reference: String?
    /// The account balance the SMS reported, in this row's currency. Absent before this was written.
    let balanceAfterMinor: Int64?
    /// How the row counts in the figures (v3). Absent in older files: an ordinary, counted row.
    let isRefund: Bool?
    let excludedFromAnalytics: Bool?
    /// The categories the amount is split across, in its currency (v4). Absent when it isn't
    /// split, and in older files.
    let splits: [SplitBackup]?
    /// Links the two rows of a transfer between the user's accounts (v5); `isTransferIn` marks the
    /// side the money arrives on. Absent on any other row, and in older files.
    let transferPairId: String?
    let isTransferIn: Bool?
    /// The names of the tags the row carries (v8). Absent when it has none, and in older files.
    let tags: [String]?
    /// The uid of the trip the row is in (v9). Absent when it is in none, and in older files.
    let tripUid: String?
    /// "PENDING" or "REIMBURSED" on an expense someone pays back (v10). Absent when it isn't one,
    /// and in older files.
    let reimbursementStatus: String?
    /// Civil date or date plus the known source clock. Older files leave it missing.
    let ruleLocalTimestamp: String?

    init(_ item: SharedBackupTransaction) {
        merchantName = item.merchantName
        category = item.category
        amountMinor = item.amountMinor
        currency = item.currency
        transactionType = item.transactionType
        occurredAtEpochMillis = item.occurredAtEpochMillis
        note = item.note
        bankName = item.bankName
        accountLast4 = item.accountLast4
        transactionHash = item.transactionHash
        reference = item.reference
        balanceAfterMinor = item.balanceAfterMinor?.int64Value
        isRefund = item.isRefund
        excludedFromAnalytics = item.excludedFromAnalytics
        splits = item.splits.isEmpty ? nil : item.splits.map(SplitBackup.init)
        transferPairId = item.transferPairId
        isTransferIn = item.transferPairId == nil ? nil : item.isTransferIn
        tags = item.tags.isEmpty ? nil : item.tags
        tripUid = item.tripUid
        reimbursementStatus = item.reimbursementStatus
        ruleLocalTimestamp = item.ruleLocalTimestamp
    }
}

struct SplitBackup: Codable {
    let category: String
    let amountMinor: Int64

    init(_ item: SharedTransactionSplit) {
        category = item.category
        amountMinor = item.amountMinor
    }
}

struct CategoryBackup: Codable {
    let name: String
    let colorHex: String
    let isIncome: Bool
    let isSystem: Bool
    let displayOrder: Int32
    let parentName: String?

    init(_ item: SharedBackupCategory) {
        name = item.name
        colorHex = item.colorHex
        isIncome = item.isIncome
        isSystem = item.isSystem
        displayOrder = item.displayOrder
        parentName = item.parentName
    }

    static func validParents(in categories: [Self]) -> Bool {
        let byName = Dictionary(grouping: categories, by: \.name)
        return categories.allSatisfy { child in
            guard let name = child.parentName else { return true }
            guard !child.isSystem, name != child.name, byName[child.name]?.count == 1,
                  let records = byName[name], records.count == 1, let parent = records.first else { return false }
            return parent.parentName == nil && parent.isIncome == child.isIncome
        }
    }
}

struct BudgetBackup: Codable {
    let name: String
    let limitMinor: Int64
    let periodType: String
    let groupType: String
    let currency: String
    let isActive: Bool
    let categoryBreakdowns: [BudgetCategoryBackup]
    /// The budget's period, start inclusive and end exclusive. Absent in files written before
    /// they were kept, and for a budget whose stored period is a placeholder.
    let startEpochMillis: Int64?
    let endEpochMillis: Int64?
    let repeatAnchor: Int32?
    let rolloverSinceEpochMillis: Int64?
    let weekendRegion: String?

    init(_ item: SharedBackupBudget) {
        name = item.name
        limitMinor = item.limitMinor
        periodType = item.periodType
        groupType = item.groupType
        currency = item.currency
        isActive = item.isActive
        categoryBreakdowns = item.categoryLimits.map(BudgetCategoryBackup.init)
        let real = Self.isPeriod(start: item.startEpochMillis, end: item.endEpochMillis)
        startEpochMillis = real ? item.startEpochMillis : nil
        endEpochMillis = real ? item.endEpochMillis : nil
        repeatAnchor = item.repeatAnchor?.int32Value
        rolloverSinceEpochMillis = item.rolloverSinceEpochMillis?.int64Value
        weekendRegion = item.weekendRegion.isEmpty ? nil : item.weekendRegion
    }

    var validBuckets: Bool {
        let typed = categoryBreakdowns.filter { $0.matchType != nil }
        let regularNames = categoryBreakdowns.filter { $0.matchType == nil }.map { Data($0.categoryName.utf8) }
        return typed.count <= 1 && Set(regularNames).count == regularNames.count &&
            typed.allSatisfy { !$0.categoryName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && $0.limitMinor >= 0 }
    }

    /// Whether a stored or backed-up period is the budget's own, on export and restore alike.
    /// Older restores stored 0…Int64.max; keeping that would pin the budget to all time.
    static func isPeriod(start: Int64, end: Int64) -> Bool {
        start > 0 && end != Int64.max && end > start
    }
}

struct BudgetCategoryBackup: Codable {
    let categoryName: String
    let limitMinor: Int64
    let matchType: String?

    init(_ item: SharedBackupBudgetCategory) {
        categoryName = item.categoryName
        limitMinor = item.limitMinor
        matchType = item.matchType
    }
}

struct AccountBackup: Codable {
    let bankName: String
    let accountLast4: String
    let balanceMinor: Int64
    let currency: String
    let accountType: String?
    let isCreditCard: Bool
    /// When this balance was recorded. Absent in files written before it was kept.
    let lastUpdatedEpochMillis: Int64?
    /// Set on an account opened in the app, so it keeps following its transactions after a
    /// restore. Absent for every other account and in files written before it was kept.
    let openingBalanceMinor: Int64?
    let lowBalanceThresholdMinor: Int64?

    init(_ item: SharedBackupAccount) {
        bankName = item.bankName
        accountLast4 = item.accountLast4
        balanceMinor = item.balanceMinor
        currency = item.currency
        accountType = item.accountType
        isCreditCard = item.isCreditCard
        lastUpdatedEpochMillis = item.updatedAtEpochMillis
        openingBalanceMinor = item.openingBalanceMinor?.int64Value
        lowBalanceThresholdMinor = item.lowBalanceThresholdMinor?.int64Value
    }
}

struct GoalBackup: Codable {
    let uid: String
    let name: String
    let targetMinor: Int64
    let currency: String
    let alreadySavedMinor: Int64
    let dueEpochMillis: Int64?
    let isArchived: Bool
    let createdAtEpochMillis: Int64?
    let contributions: [GoalContributionBackup]

    init(_ item: SharedBackupGoal) {
        uid = item.uid
        name = item.name
        targetMinor = item.targetMinor
        currency = item.currency
        alreadySavedMinor = item.alreadySavedMinor
        dueEpochMillis = item.dueEpochMillis?.int64Value
        isArchived = item.isArchived
        createdAtEpochMillis = item.createdAtEpochMillis
        contributions = item.contributions.map(GoalContributionBackup.init)
    }
}

/// Money put toward a goal (positive) or taken out (negative), in the goal's currency.
struct GoalContributionBackup: Codable {
    let uid: String
    let amountMinor: Int64
    let occurredAtEpochMillis: Int64
    let note: String?
    let sourceTransactionIndex: Int32?

    init(_ item: SharedBackupGoalContribution) {
        uid = item.uid
        amountMinor = item.amountMinor
        occurredAtEpochMillis = item.occurredAtEpochMillis
        note = item.note
        sourceTransactionIndex = item.sourceTransactionIndex?.int32Value
    }
}

/// Money lent (`LENT`, owed to me) or borrowed (`BORROWED`, I owe), with what was paid back.
struct LoanBackup: Codable {
    let uid: String
    let personName: String
    let direction: String
    let amountMinor: Int64
    let currency: String
    let note: String?
    let occurredAtEpochMillis: Int64
    let createdAtEpochMillis: Int64?
    let payments: [LoanPaymentBackup]
    let isArchived: Bool?

    init(_ item: SharedBackupLoan) {
        uid = item.uid
        personName = item.personName
        direction = item.direction
        amountMinor = item.amountMinor
        currency = item.currency
        note = item.note
        occurredAtEpochMillis = item.occurredAtEpochMillis
        createdAtEpochMillis = item.createdAtEpochMillis
        payments = item.payments.map(LoanPaymentBackup.init)
        isArchived = item.isArchived ? true : nil
    }
}

/// Money paid back on a loan, above zero and in the loan's currency.
struct LoanPaymentBackup: Codable {
    let uid: String
    let amountMinor: Int64
    let occurredAtEpochMillis: Int64
    let note: String?
    let sourceTransactionIndex: Int32?

    init(_ item: SharedBackupLoanPayment) {
        uid = item.uid
        amountMinor = item.amountMinor
        occurredAtEpochMillis = item.occurredAtEpochMillis
        note = item.note
        sourceTransactionIndex = item.sourceTransactionIndex?.int32Value
    }
}

/// A trip, without its transactions (each names the trip it is in). Its first and last days,
/// both included, are midnight UTC of each date. The last day is optional.
struct TripBackup: Codable {
    let uid: String
    let name: String
    let note: String?
    let startEpochMillis: Int64?
    let endEpochMillis: Int64?
    let createdAtEpochMillis: Int64?
    let automaticAssignment: Bool?
    let exclusions: [TripExclusionBackup]?

    init(_ item: SharedBackupTrip) {
        uid = item.uid
        name = item.name
        note = item.note
        startEpochMillis = item.startEpochMillis?.int64Value
        endEpochMillis = item.endEpochMillis?.int64Value
        createdAtEpochMillis = item.createdAtEpochMillis
        automaticAssignment = item.automaticAssignment ? true : nil
        exclusions = item.exclusions.isEmpty ? nil : item.exclusions.map(TripExclusionBackup.init)
    }
}

struct TripExclusionBackup: Codable {
    let transactionHash: String?
    let sourceTransactionIndex: Int32?

    init(_ item: SharedBackupTripExclusion) {
        transactionHash = item.transactionHash
        sourceTransactionIndex = item.sourceTransactionIndex?.int32Value
    }

    var row: SharedBackupTripExclusion {
        SharedBackupTripExclusion(
            transactionHash: transactionHash,
            sourceTransactionIndex: sourceTransactionIndex.map { KotlinInt(value: $0) }
        )
    }
}

struct BackupRestoreReview: View {
    @ObservedObject var manager: ExportImportManager

    var body: some View {
        NavigationStack {
            if let pending = manager.pendingRestore {
                Form {
                    Section {
                        Text(pending.message).font(AppTypography.body)
                    }
                }
                .navigationTitle(pending.isMerge ? "Android Import" : "Replace Your Data?")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel", action: manager.cancelRestoreReview)
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(pending.isMerge ? "Merge" : "Replace", role: pending.isMerge ? nil : .destructive) {
                            manager.confirmRestore()
                        }
                    }
                }
            } else if let request = manager.pendingAndroidSource {
                AndroidBackupProfilePicker(request: request, manager: manager)
                    .id(request.id)
            }
        }
    }
}

private struct AndroidBackupProfilePicker: View {
    let request: ExportImportManager.AndroidSourceRequest
    @ObservedObject var manager: ExportImportManager
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @State private var selectedProfile: Int64?
    @State private var includeShared = false

    var body: some View {
        Form {
            Section {
                Picker("Source", selection: $selectedProfile) {
                    Text("Choose an Android profile").tag(nil as Int64?)
                    ForEach(request.source.profiles, id: \.id) { profile in
                        Text(AmountPrivacy.maskAmounts(in: profile.name, hidden: amountsHidden)).tag(Optional(profile.id))
                    }
                }
                if let profile = request.source.profiles.first(where: { $0.id == selectedProfile }) {
                    let rows = Int(profile.transactions)
                    Text(ExportImportManager.PendingRestore.count(rows, "transaction"))
                        .foregroundStyle(.secondary)
                }
                LabeledContent("Destination") { MaskedText(manager.destinationProfileName) }
            } footer: {
                Text("To keep the ledgers separate, open the matching iPhone profile before importing. Android transactions without a profile follow their linked account, then Personal. Ambiguous rows are skipped.")
            }
            Section {
                Toggle("Include Shared Planning and Settings", isOn: $includeShared)
            } footer: {
                Text("Includes eligible goals, loans, budgets and bank message templates that Android stores outside its profile filters. Related categories, tags, splits, trips and receipts are checked with the selected transactions.")
            }
            if manager.isImporting { ProgressView("Preparing preview…") }
        }
        .navigationTitle("Android Profile")
        .navigationBarTitleDisplayMode(.inline)
        .disabled(manager.isImporting)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel", action: manager.cancelRestoreReview)
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Continue") {
                    if let selectedProfile { manager.chooseAndroidProfile(selectedProfile, includeShared: includeShared) }
                }
                .disabled(selectedProfile == nil || manager.isImporting)
            }
        }
    }
}
