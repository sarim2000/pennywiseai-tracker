import Foundation
import Shared

/// Builds the same native archive for a manual export and for a chosen backup folder.
struct NativeBackupArchive: Sendable {
    let data: Data
    let omittedReceipts: Int

    static func encode(
        _ export: SharedBackupExport, preferences: NativeBackupPreferences, includeReceipts: Bool,
        receiptStore: TransactionReceiptStore, at date: Date
    ) async throws -> NativeBackupArchive {
        let receipts: (items: [ReceiptArchiveItem], omitted: Int)
        if includeReceipts {
            receipts = await receiptStore.archive(transactionIDs: export.transactionIds.map(\.int64Value))
        } else {
            receipts = ([], 0)
        }
        let categoryNames = Set(export.snapshot.categories.map(\.name))
        var scopedPreferences = preferences
        scopedPreferences.categoryIcons = preferences.categoryIcons?.filter { categoryNames.contains($0.key) }
        scopedPreferences.homeAccounts = preferences.homeAccounts?.scoped(to: export.snapshot.accounts)
        let backup = BackupPayload(
            exporting: export.snapshot, exportDate: date,
            receipts: receipts.items, omittedReceiptCount: receipts.omitted, preferences: scopedPreferences
        )
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return NativeBackupArchive(data: try encoder.encode(backup), omittedReceipts: receipts.omitted)
    }
}
