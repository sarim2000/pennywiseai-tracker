import Foundation
import SwiftUI
import Shared

final class ExportImportManager: ObservableObject {
    private let facade = PennyWiseSharedFacade.companion.shared

    @Published var isExporting = false
    @Published var isImporting = false
    @Published var statusMessage: String?
    /// Why the picked file was not imported. Shown as an alert; nothing was written.
    @Published var importRefusal: String?
    /// A readable backup waiting for the user to confirm it replaces what's on this iPhone.
    @Published var pendingRestore: PendingRestore?

    struct PendingRestore {
        let snapshot: SharedBackupSnapshot
        /// When the backup was made, so the user can tell which file they picked.
        var madeOn: Date?

        /// "12 transactions, 3 categories, 1 budget, 2 accounts, 1 savings goal, 2 loans and 1 trip"
        var summary: String {
            var parts = [
                Self.count(snapshot.transactions.count, "transaction"),
                Self.count(snapshot.categories.count, "category", plural: "categories"),
                Self.count(snapshot.budgets.count, "budget"),
                Self.count(snapshot.accounts.count, "account"),
            ]
            if let goals = snapshot.goals { parts.append(Self.count(goals.count, "savings goal")) }
            if let loans = snapshot.loans { parts.append(Self.count(loans.count, "loan")) }
            if let trips = snapshot.trips { parts.append(Self.count(trips.count, "trip")) }
            return ListFormatter.localizedString(byJoining: parts)
        }

        /// The confirm alert's message. A backup made before goals (or loans, or trips) were kept
        /// leaves this iPhone's goals (or loans, or trips) alone. Trips it leaves lose their
        /// transactions all the same, since those are replaced.
        var message: String {
            let made = madeOn.map { " from \($0.formatted(date: .abbreviated, time: .omitted))" } ?? ""
            var replaced = ["transactions", "categories", "budgets", "accounts"]
            var kept = ["Subscriptions", "rules", "cards"]
            if snapshot.goals != nil { replaced.append("savings goals") } else { kept.append("savings goals") }
            if snapshot.loans != nil { replaced.append("loans") } else { kept.append("loans") }
            if snapshot.trips != nil { replaced.append("trips") }
            let tripsNote = snapshot.trips == nil ? " Trips stay, without their transactions." : ""
            return "This backup\(made) has \(summary). They replace the \(Self.join(replaced)) on this iPhone. "
                + "\(Self.join(kept)) stay as they are.\(tripsNote)"
        }

        /// "a, b and c"
        static func join(_ items: [String]) -> String {
            guard let last = items.last, items.count > 1 else { return items.first ?? "" }
            return items.dropLast().joined(separator: ", ") + " and " + last
        }

        static func count(_ n: Int, _ singular: String, plural: String? = nil) -> String {
            "\(n) \(n == 1 ? singular : (plural ?? singular + "s"))"
        }
    }

    // MARK: - Export

    func exportBackup(from viewController: UIViewController? = nil) {
        isExporting = true
        statusMessage = nil

        guard let snapshot = facade.exportBackupSnapshot() else {
            isExporting = false
            statusMessage = "Export failed: couldn't read your data"
            return
        }
        let backup = BackupPayload(exporting: snapshot, exportDate: Date())

        do {
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            let data = try encoder.encode(backup)

            let fileName = "PennyWise-Backup-\(backupDateString()).json"
            let tempURL = FileManager.default.temporaryDirectory.appendingPathComponent(fileName)
            try data.write(to: tempURL)

            isExporting = false
            presentShareSheet(fileURL: tempURL, from: viewController)
        } catch {
            isExporting = false
            statusMessage = "Export failed: \(error.localizedDescription)"
        }
    }

    // MARK: - Import

    /// Reads and checks the picked file. Nothing is written until the user confirms `pendingRestore`.
    func importBackup(from url: URL) {
        isImporting = true
        statusMessage = nil
        importRefusal = nil
        pendingRestore = nil
        defer { isImporting = false }

        let accessing = url.startAccessingSecurityScopedResource()
        defer {
            if accessing { url.stopAccessingSecurityScopedResource() }
        }

        let data: Data
        do {
            data = try Data(contentsOf: url)
        } catch {
            statusMessage = "Import failed: \(error.localizedDescription)"
            return
        }
        // Decide what the file is, and convert every row, before anything is written.
        switch BackupReader.read(data).flatMap({ payload in payload.snapshot().map { (payload, $0) } }) {
        case .success(let (payload, snapshot)):
            pendingRestore = PendingRestore(snapshot: snapshot, madeOn: ISO8601DateFormatter().date(from: payload.exportDate))
        case .failure(let refusal):
            importRefusal = refusal.message
        }
    }

    /// Replaces this iPhone's transactions, categories, budgets, accounts and (when the backup has them) goals, loans and trips, all at once.
    func confirmRestore() {
        guard let pending = pendingRestore else { return }
        pendingRestore = nil
        let result = facade.restoreBackup(snapshot: pending.snapshot)
        if let error = result.error {
            statusMessage = "Restore failed, nothing was changed: \(error)"
            return
        }
        AppColors.reloadCategoryColors()
        var restored = [
            PendingRestore.count(Int(result.transactions), "transaction"),
            PendingRestore.count(Int(result.categories), "category", plural: "categories"),
            PendingRestore.count(Int(result.budgets), "budget"),
            PendingRestore.count(Int(result.accounts), "account"),
        ]
        if pending.snapshot.goals != nil { restored.append(PendingRestore.count(Int(result.goals), "savings goal")) }
        if pending.snapshot.loans != nil { restored.append(PendingRestore.count(Int(result.loans), "loan")) }
        if pending.snapshot.trips != nil { restored.append(PendingRestore.count(Int(result.trips), "trip")) }
        statusMessage = "Restored " + ListFormatter.localizedString(byJoining: restored)
    }

    // MARK: - Helpers

    private func backupDateString() -> String {
        let fmt = DateFormatter()
        fmt.dateFormat = "yyyy-MM-dd"
        return fmt.string(from: Date())
    }

    private func presentShareSheet(fileURL: URL, from viewController: UIViewController?) {
        let vc = viewController ?? topViewController()
        guard let vc = vc else { return }

        let activityVC = UIActivityViewController(
            activityItems: [fileURL],
            applicationActivities: nil
        )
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
        case unreadable

        var message: String {
            switch self {
            case .encryptedAndroid:
                return "This is an encrypted backup from PennyWise for Android. "
                    + "Encrypted backups can't be imported on iPhone yet. Nothing was imported."
            case .android:
                return "This backup is from PennyWise for Android. "
                    + "Importing Android backups on iPhone isn't supported yet. Nothing was imported."
            case .newerVersion:
                return "This backup was made by a newer version of PennyWise. "
                    + "Update the app, then import it again. Nothing was imported."
            case .amountTooLarge:
                return "An amount in this backup is too large to restore. Nothing was imported."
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
        return .success(payload)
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
    static let currentVersion = 10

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

    /// A backed-up amount in today's minor units. v1 held every amount as value × 100; v2 holds
    /// 3-decimal currencies (JOD, KWD…) as value × 1000 (shared MinorUnits), so a v1 amount in
    /// one is × 10. Nil when that would overflow, and then the whole file is refused.
    static func minorUnits(_ amount: Int64, currency: String, version: Int) -> Int64? {
        guard version == 1 else { return amount }
        let (scaled, overflow) = amount.multipliedReportingOverflow(by: MinorUnits.shared.factor(currency: currency) / 100)
        return overflow ? nil : scaled
    }

    init(exporting snapshot: SharedBackupSnapshot, exportDate: Date) {
        version = Self.currentVersion
        self.exportDate = ISO8601DateFormatter().string(from: exportDate)
        transactions = snapshot.transactions.map(TransactionBackup.init)
        categories = snapshot.categories.map(CategoryBackup.init)
        budgets = snapshot.budgets.map(BudgetBackup.init)
        accounts = snapshot.accounts.map(AccountBackup.init)
        goals = (snapshot.goals ?? []).map(GoalBackup.init)
        loans = (snapshot.loans ?? []).map(LoanBackup.init)
        trips = (snapshot.trips ?? []).map(TripBackup.init)
    }

    /// Every row in today's units, ready to restore, or a refusal if any row can't be converted:
    /// a restore writes the whole file or nothing. Files written before budgets and accounts
    /// carried dates get this month (device calendar) and `now`.
    func snapshot(now: Date = Date(), calendar: Calendar = .current) -> Result<SharedBackupSnapshot, BackupReader.Refusal> {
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
                limits.append(SharedBackupBudgetCategory(categoryName: cb.categoryName, limitMinor: catLimit))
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
                startEpochMillis: window.0, endEpochMillis: window.1, categoryLimits: limits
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
            restoredAccounts.append(SharedBackupAccount(
                bankName: acc.bankName, accountLast4: acc.accountLast4, balanceMinor: balance,
                currency: acc.currency, accountType: type, isCreditCard: acc.isCreditCard,
                updatedAtEpochMillis: acc.lastUpdatedEpochMillis ?? nowMillis,
                openingBalanceMinor: opening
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
                reimbursementStatus: tx.reimbursementStatus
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
                    contributions.append(SharedBackupGoalContribution(
                        uid: c.uid, amountMinor: amount, occurredAtEpochMillis: c.occurredAtEpochMillis, note: c.note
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
                    payments.append(SharedBackupLoanPayment(
                        uid: p.uid, amountMinor: paid, occurredAtEpochMillis: p.occurredAtEpochMillis, note: p.note
                    ))
                }
                converted.append(SharedBackupLoan(
                    uid: loan.uid, personName: loan.personName, direction: loan.direction, amountMinor: amount,
                    currency: loan.currency, note: loan.note, occurredAtEpochMillis: loan.occurredAtEpochMillis,
                    createdAtEpochMillis: loan.createdAtEpochMillis ?? nowMillis, payments: payments
                ))
            }
            restoredLoans = converted
        }

        return .success(SharedBackupSnapshot(
            categories: categories.map {
                SharedBackupCategory(
                    name: $0.name, colorHex: $0.colorHex, isIncome: $0.isIncome,
                    isSystem: $0.isSystem, displayOrder: $0.displayOrder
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
                    createdAtEpochMillis: $0.createdAtEpochMillis ?? nowMillis
                )
            }
        ))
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

    init(_ item: SharedBackupCategory) {
        name = item.name
        colorHex = item.colorHex
        isIncome = item.isIncome
        isSystem = item.isSystem
        displayOrder = item.displayOrder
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

    init(_ item: SharedBackupBudgetCategory) {
        categoryName = item.categoryName
        limitMinor = item.limitMinor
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

    init(_ item: SharedBackupAccount) {
        bankName = item.bankName
        accountLast4 = item.accountLast4
        balanceMinor = item.balanceMinor
        currency = item.currency
        accountType = item.accountType
        isCreditCard = item.isCreditCard
        lastUpdatedEpochMillis = item.updatedAtEpochMillis
        openingBalanceMinor = item.openingBalanceMinor?.int64Value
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

    init(_ item: SharedBackupGoalContribution) {
        uid = item.uid
        amountMinor = item.amountMinor
        occurredAtEpochMillis = item.occurredAtEpochMillis
        note = item.note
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
    }
}

/// Money paid back on a loan, above zero and in the loan's currency.
struct LoanPaymentBackup: Codable {
    let uid: String
    let amountMinor: Int64
    let occurredAtEpochMillis: Int64
    let note: String?

    init(_ item: SharedBackupLoanPayment) {
        uid = item.uid
        amountMinor = item.amountMinor
        occurredAtEpochMillis = item.occurredAtEpochMillis
        note = item.note
    }
}

/// A trip, without its transactions (each names the trip it is in). Its first and last days,
/// both included, are midnight UTC of each date, or both absent.
struct TripBackup: Codable {
    let uid: String
    let name: String
    let note: String?
    let startEpochMillis: Int64?
    let endEpochMillis: Int64?
    let createdAtEpochMillis: Int64?

    init(_ item: SharedBackupTrip) {
        uid = item.uid
        name = item.name
        note = item.note
        startEpochMillis = item.startEpochMillis?.int64Value
        endEpochMillis = item.endEpochMillis?.int64Value
        createdAtEpochMillis = item.createdAtEpochMillis
    }
}
