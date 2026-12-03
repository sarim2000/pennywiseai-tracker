import SwiftUI

@main
struct iosAppApp: App {
    @ObservedObject private var appLock = AppLockManager.shared
    @ObservedObject private var quickAddRequests = QuickAddControlRequests.shared
    @State private var externalStatement: StatementDocument?
    @State private var externalImportResult: String?

    // Set by the pennywise://add deep link. Back Tap can't reach an app
    // directly, so the user points Settings > Accessibility > Touch > Back Tap
    // at a Shortcut that opens this URL.
    @State private var showQuickAdd = false
    @State private var handledQuickAddRequest = 0

    var body: some Scene {
        WindowGroup {
            MainTabView(showQuickAdd: $showQuickAdd)
                .modifier(WidgetSnapshotLifecycle())
                .modifier(ShareInboxSurface())
                .modifier(BudgetAlertSurface())
                .modifier(FolderBackupLifecycle())
                .onReceive(quickAddRequests.$sequence) { sequence in
                    if sequence != handledQuickAddRequest {
                        handledQuickAddRequest = sequence
                        showQuickAdd = true
                    }
                }
                .onOpenURL { url in
                    if url.scheme == "pennywise" {
                        if url.host == "add" { showQuickAdd = true }
                        return
                    }
                    guard StatementDocument.accepts(url) else { return }
                    externalStatement = StatementDocument(url: url)
                }
                .sheet(item: Binding(
                    get: { appLock.isLocked ? nil : externalStatement },
                    set: { externalStatement = $0 }
                )) { document in
                    StatementImportFlow(document: document) { externalImportResult = $0 }
                }
                .alert(
                    "Statement Import",
                    isPresented: Binding(
                        get: { externalImportResult != nil },
                        set: { if !$0 { externalImportResult = nil } }
                    )
                ) {
                    Button("OK", role: .cancel) { externalImportResult = nil }
                } message: {
                    Text(externalImportResult ?? "")
                }
        }
    }
}
