import SwiftUI
import Shared

@main
struct iosAppApp: App {
    @UIApplicationDelegateAdaptor(PlanningNotificationAppDelegate.self) private var notificationAppDelegate
    @ObservedObject private var planningNotificationRequests = PlanningNotificationRequests.shared
    @ObservedObject private var appLock = AppLockManager.shared
    @ObservedObject private var quickAddRequests = QuickAddControlRequests.shared
    @ObservedObject private var bankSmsCheckupRequests = BankSmsCheckupRequests.shared
    @ObservedObject private var profiles = LocalProfilesStore.shared
    @State private var externalStatement: ScopedStatement?
    @State private var externalImportResult: String?

    // Set by the pennywise://add deep link. Back Tap can't reach an app
    // directly, so the user points Settings > Accessibility > Touch > Back Tap
    // at a Shortcut that opens this URL.
    @State private var showQuickAdd = false
    @State private var navigationRequest: AppNavigationRequest?
    @State private var handledQuickAddRequest = 0

    private struct ScopedStatement: Identifiable {
        let document: StatementDocument
        let facade: PennyWiseSharedFacade
        var id: UUID { document.id }
    }

    var body: some Scene {
        WindowGroup {
            let profile = profiles.activeProfile
            let facade = PennyWiseSharedFacade.companion.facadeForProfile(profileId: profile.id)
            if profiles.pendingErase?.profileID == profile.id {
                eraseProgress
                    .task(id: bankSmsCheckupRequests.pending) {
                        if let request = bankSmsCheckupRequests.pending {
                            bankSmsCheckupRequests.consume(request)
                        }
                    }
            } else {
                MainTabView(
                    showQuickAdd: $showQuickAdd, navigationRequest: $navigationRequest, profile: profile, facade: facade
                )
                    .modifier(WidgetSnapshotLifecycle(facade: facade))
                    .modifier(ShareInboxSurface(facade: facade))
                    .modifier(BudgetAlertSurface(facade: facade))
                    .modifier(FolderBackupLifecycle())
                    .modifier(WebhookLifecycle(facade: facade))
                    .modifier(AIRelayLifecycle(facade: facade))
                    .onReceive(quickAddRequests.$sequence) { sequence in
                        if sequence != handledQuickAddRequest {
                            handledQuickAddRequest = sequence
                            showQuickAdd = true
                        }
                    }
                    .task(id: bankSmsCheckupRequests.pending) {
                        guard !Task.isCancelled, let request = bankSmsCheckupRequests.pending else { return }
                        defer { bankSmsCheckupRequests.consume(request) }
                        guard facade.isCurrentProfileScope, request.profileID == facade.profileId,
                              profiles.activeProfile.id == request.profileID,
                              profiles.pendingErase?.profileID != request.profileID else { return }
                        navigationRequest = AppNavigationRequest(destination: .bankSmsCheckup, profileID: request.profileID)
                    }
                    .task(id: planningNotificationRequests.pending) {
                        guard !Task.isCancelled, let request = planningNotificationRequests.pending else { return }
                        defer { planningNotificationRequests.consume(request) }
                        guard facade.isCurrentProfileScope, request.profileID == facade.profileId,
                              profiles.activeProfile.id == request.profileID,
                              profiles.pendingErase?.profileID != request.profileID else { return }
                        navigationRequest = request
                    }
                    .onOpenURL { url in
                        if url.scheme == "pennywise" {
                            if url.host == "add" {
                                showQuickAdd = true
                            } else if let kind = WidgetSnapshot.Kind(destinationURL: url) {
                                navigationRequest = AppNavigationRequest(destination: .financialWidget(kind), profileID: facade.profileId)
                            }
                            return
                        }
                        guard StatementDocument.accepts(url) else { return }
                        externalStatement = ScopedStatement(document: StatementDocument(url: url), facade: facade)
                    }
                    .sheet(item: Binding(
                        get: {
                            guard !appLock.isLocked, let statement = externalStatement,
                                  statement.facade.isCurrentProfileScope, statement.facade.profileId == facade.profileId else { return nil }
                            return statement
                        },
                        set: { externalStatement = $0 }
                    )) { statement in
                        StatementImportFlow(document: statement.document, facade: statement.facade) {
                            if statement.facade.isCurrentProfileScope, profiles.activeProfile.id == statement.facade.profileId {
                                externalImportResult = $0
                            }
                        }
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
                    .id("\(profile.id).\(profiles.resetRevision)")
                    .onChange(of: profile.id) { _ in
                        externalStatement = nil
                        externalImportResult = nil
                        showQuickAdd = false
                        navigationRequest = nil
                    }
                    .onChange(of: profiles.resetRevision) { _ in
                        externalStatement = nil
                        externalImportResult = nil
                        showQuickAdd = false
                        navigationRequest = nil
                    }
            }
        }
    }

    private var eraseProgress: some View {
        Group {
            if appLock.isLocked {
                LockScreenView()
            } else if profiles.busy {
                ProgressView("Erasing profile data…")
            } else {
                VStack(spacing: AppSpacing.md) {
                    Text(profiles.eraseError ?? String(localized: "Profile erasure is pending."))
                    Button("Resume Profile Erasure") { Task { await profiles.resumeErase() } }
                        .buttonStyle(.borderedProminent)
                }
                .padding()
            }
        }
        .task(id: appLock.isLocked) {
            if !appLock.isLocked { await profiles.resumeErase() }
        }
    }
}
