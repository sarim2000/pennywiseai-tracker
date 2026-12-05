import Foundation
import Shared
import SwiftUI

struct LocalLedgerProfile: Identifiable, Codable, Equatable, Sendable {
    let id: String
    var name: String

    static let personalID = "personal"
    static var personal: Self { Self(id: personalID, name: String(localized: "Personal")) }
}

struct LocalProfileCatalog: Codable, Equatable, Sendable {
    var profiles = [LocalLedgerProfile.personal]
    var activeID = LocalLedgerProfile.personalID
    var shortcutID = LocalLedgerProfile.personalID

    var active: LocalLedgerProfile { profiles.first { $0.id == activeID } ?? .personal }
    var shortcut: LocalLedgerProfile { profiles.first { $0.id == shortcutID } ?? .personal }
}

struct PendingLedgerErase: Codable, Equatable, Sendable {
    let profileID: String
    let removeProfile: Bool
}

/// Profile names are local metadata. Only the generated IDs are used in storage keys.
enum LocalProfilePreferences {
    private static let catalogKey = "localLedgerProfilesV1"
    private static let eraseKey = "pendingLocalLedgerEraseV1"

    static func catalog(defaults: UserDefaults = .standard) -> LocalProfileCatalog {
        guard let data = defaults.data(forKey: catalogKey),
              var catalog = try? JSONDecoder().decode(LocalProfileCatalog.self, from: data) else { return LocalProfileCatalog() }
        var seen: Set<String> = []
        catalog.profiles = catalog.profiles.filter { profile in
            let validID = profile.id == LocalLedgerProfile.personalID ||
                UUID(uuidString: profile.id)?.uuidString.lowercased() == profile.id
            return validID && !profile.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && seen.insert(profile.id).inserted
        }
        if !seen.contains(LocalLedgerProfile.personalID) { catalog.profiles.insert(.personal, at: 0) }
        catalog.activeID = catalog.active.id
        catalog.shortcutID = catalog.shortcut.id
        return catalog
    }

    static func save(_ catalog: LocalProfileCatalog, defaults: UserDefaults = .standard) throws {
        defaults.set(try JSONEncoder().encode(catalog), forKey: catalogKey)
    }

    static func key(_ original: String, profileId: String) -> String {
        profileId == LocalLedgerProfile.personalID ? original : "ledger.\(profileId).\(original)"
    }

    static var shortcutFacade: PennyWiseSharedFacade {
        PennyWiseSharedFacade.companion.facadeForProfile(profileId: catalog().shortcut.id)
    }

    static func pendingErase(defaults: UserDefaults = .standard) -> PendingLedgerErase? {
        guard let data = defaults.data(forKey: eraseKey) else { return nil }
        return try? JSONDecoder().decode(PendingLedgerErase.self, from: data)
    }

    static func writePendingErase(_ pending: PendingLedgerErase?, defaults: UserDefaults = .standard) throws {
        if let pending {
            defaults.set(try JSONEncoder().encode(pending), forKey: eraseKey)
        } else {
            defaults.removeObject(forKey: eraseKey)
        }
    }

    static func isErasePending(_ profileID: String) -> Bool { pendingErase()?.profileID == profileID }
}

@MainActor
final class LocalProfilesStore: ObservableObject {
    static let shared = LocalProfilesStore()
    static let maxNameLength = 40

    @Published private(set) var catalog: LocalProfileCatalog
    @Published private(set) var busy = false
    @Published private(set) var pendingErase: PendingLedgerErase?
    @Published private(set) var resetRevision = 0
    @Published private(set) var eraseError: String?
    var activeProfile: LocalLedgerProfile { catalog.active }

    private init() {
        let state = LocalProfilePreferences.catalog()
        let pending = LocalProfilePreferences.pendingErase()
        catalog = state
        if let pending, state.profiles.contains(where: { $0.id == pending.profileID }) {
            PennyWiseSharedFacade.companion.fenceProfile(profileId: pending.profileID)
            pendingErase = pending
        } else if pending != nil {
            try? LocalProfilePreferences.writePendingErase(nil)
        }
        PennyWiseSharedFacade.companion.selectProfile(profileId: state.active.id)
    }

    func switchTo(_ profile: LocalLedgerProfile) async throws {
        guard catalog.profiles.contains(where: { $0.id == profile.id }), activeProfile.id != profile.id,
              pendingErase?.profileID != profile.id else { return }
        var next = catalog
        next.activeID = profile.id
        try await activate(next, profileID: profile.id)
    }

    func create(name: String) async throws {
        let profile = LocalLedgerProfile(id: UUID().uuidString.lowercased(), name: try checkedName(name))
        var next = catalog
        next.profiles.append(profile)
        next.activeID = profile.id
        try await activate(next, profileID: profile.id)
    }

    func rename(_ profile: LocalLedgerProfile, name: String) throws {
        guard !busy, let index = catalog.profiles.firstIndex(where: { $0.id == profile.id }) else { return }
        var next = catalog
        next.profiles[index].name = try checkedName(name, ignoring: profile.id)
        try LocalProfilePreferences.save(next)
        catalog = next
    }

    func shortcutUses(_ id: String) throws {
        guard !busy, catalog.profiles.contains(where: { $0.id == id }) else { return }
        var next = catalog
        next.shortcutID = id
        try LocalProfilePreferences.save(next)
        catalog = next
    }

    func erase(_ profile: LocalLedgerProfile, removeProfile: Bool) async throws {
        guard !busy, pendingErase == nil, catalog.profiles.contains(where: { $0.id == profile.id }),
              !removeProfile || profile.id != LocalLedgerProfile.personalID else { return }
        let pending = PendingLedgerErase(profileID: profile.id, removeProfile: removeProfile)
        try LocalProfilePreferences.writePendingErase(pending)
        PennyWiseSharedFacade.companion.fenceProfile(profileId: profile.id)
        pendingErase = pending
        await resumeErase()
    }

    func resumeErase() async {
        guard !busy, let pendingErase, !AppLockManager.shared.isLocked, UIApplication.shared.isProtectedDataAvailable else { return }
        busy = true
        eraseError = nil
        defer { busy = false }

        let profileID = pendingErase.profileID
        PlanningNotificationRequests.shared.discard(profileID: profileID)
        PlanningNotificationLink.retireScope(profileID: profileID)
        SavedTransactionNotificationTargets.clear(profileID: profileID)
        BillReminderTargets.clear(profileID: profileID)
        let facade = PennyWiseSharedFacade.companion.facadeForProfile(profileId: profileID)
        let folderBackup = FolderBackup.forProfile(facade)
        let receipts = TransactionReceiptStore.forLedger(facade)
        let erasedActive = activeProfile.id == profileID
        if erasedActive { WidgetSnapshotPublisher.clearPublishedLedger() }
        await SpendingInsightNudges.cancelProfile(profileID, erase: true)
        await LedgerSummaryReminders.cancelProfile(profileID, erase: true)

        do {
            try await facade.clearProfileLedger()
            try await receipts.eraseProfileReceipts()
            try PendingAiSms.eraseProfileState(profileID)
            #if canImport(FoundationModels)
            try LocalChatHistory.forProfile(profileID).clear()
            #endif
            try await folderBackup.eraseProfileState()
            try WebhookDelivery.eraseProfile(facade)
            try AIRelayClient.eraseProfile(profileID)
            await BankSmsImport.eraseProfileNotifications(profileID)
            await SubscriptionReminders.eraseProfileNotifications(profileID)
            await BudgetAlerts.eraseProfileHistory(profileID)
            MerchantAliasStore.eraseCachedProfile(profileID)

            let defaults = UserDefaults.standard
            BankSmsAutomationStatus.erase(profileID: profileID, defaults: defaults)
            for setting in [
                BankMessagePreferences.storageKey, TaughtBankSmsPreferences.storageKey,
                CategoryIconPreferences.storageKey, HomeAccountPreferences.storageKey, SpendingChallengeArchive.storageKey,
                SubscriptionReminders.storageKey, "saveLocalChatHistory", "androidBackupExportSourceId",
            ] {
                defaults.removeObject(forKey: LocalProfilePreferences.key(setting, profileId: profileID))
            }

            var next = catalog
            if pendingErase.removeProfile {
                next.profiles.removeAll { $0.id == profileID }
                if next.activeID == profileID { next.activeID = LocalLedgerProfile.personalID }
                if next.shortcutID == profileID { next.shortcutID = LocalLedgerProfile.personalID }
                try LocalProfilePreferences.save(next)
            } else {
                try await facade.reopenClearedProfile()
            }
            if erasedActive {
                PennyWiseSharedFacade.companion.selectProfile(profileId: next.active.id)
                CategoryIconStore.shared.reload()
                AppColors.reloadCategoryColors()
                resetRevision += 1
            }
            try LocalProfilePreferences.writePendingErase(nil)
            catalog = next
            self.pendingErase = nil
        } catch {
            eraseError = String(localized: "Profile erasure couldn't finish. Unlock the app and retry.")
        }
    }

    private func activate(_ next: LocalProfileCatalog, profileID: String) async throws {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        let scope = PennyWiseSharedFacade.companion.facadeForProfile(profileId: profileID)
        try await scope.prepareProfile()
        try Task.checkCancellation()
        try LocalProfilePreferences.save(next)
        let previousProfileID = activeProfile.id
        PlanningNotificationRequests.shared.discard(profileID: previousProfileID)
        PennyWiseSharedFacade.companion.selectProfile(profileId: profileID)
        WidgetSnapshotPublisher.clearPublishedLedger()
        CategoryIconStore.shared.reload()
        AppColors.reloadCategoryColors()
        catalog = next
        await SpendingInsightNudges.cancelProfile(previousProfileID)
        await LedgerSummaryReminders.cancelProfile(previousProfileID)
    }

    private func checkedName(_ candidate: String, ignoring id: String? = nil) throws -> String {
        let name = candidate.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, name.count <= Self.maxNameLength else { throw ProfileError.invalidName }
        guard !catalog.profiles.contains(where: { $0.id != id && $0.name.caseInsensitiveCompare(name) == .orderedSame }) else {
            throw ProfileError.duplicateName
        }
        return name
    }

    private enum ProfileError: LocalizedError {
        case invalidName, duplicateName
        var errorDescription: String? {
            switch self {
            case .invalidName: return String(localized: "Enter a profile name with up to 40 characters.")
            case .duplicateName: return String(localized: "A profile already has that name.")
            }
        }
    }
}

struct LocalProfilesScreen: View {
    @ObservedObject private var profiles = LocalProfilesStore.shared
    @State private var edit: EditRequest?
    @State private var problem: String?
    @State private var eraseRequest: EraseRequest?

    private struct EraseRequest {
        let profile: LocalLedgerProfile
        var removeProfile = false
    }

    private struct EditRequest: Identifiable {
        let id = UUID()
        var profile: LocalLedgerProfile? = nil
    }

    var body: some View {
        List {
            Section {
                ForEach(profiles.catalog.profiles) { profile in
                    HStack(spacing: AppSpacing.md) {
                        Button {
                            Task { await switchProfile(profile) }
                        } label: {
                            HStack {
                                MaskedText(profile.name).foregroundStyle(Color.primary)
                                Spacer()
                                if profile.id == profiles.activeProfile.id {
                                    Image(systemName: "checkmark").foregroundStyle(.tint)
                                }
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(profile.id == profiles.activeProfile.id ? .isSelected : [])
                        Button {
                            edit = EditRequest(profile: profile)
                        } label: {
                            Image(systemName: "pencil")
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel("Rename Profile")
                    }
                }
                Button {
                    edit = EditRequest()
                } label: {
                    Label("Add Profile", systemImage: "plus")
                }
            } footer: {
                Text("Each profile has its own ledger, planning data, receipts and backups.")
            }
            Section {
                Picker("Shortcut destination", selection: Binding(get: { profiles.catalog.shortcutID }, set: setShortcutProfile)) {
                    ForEach(profiles.catalog.profiles) { profile in
                        MaskedText(profile.name).tag(profile.id)
                    }
                }
            } footer: {
                Text("Shortcuts and Siri use this profile even when you open another one. Review imports and add transactions in the profile you have open.")
            }
            Section("Profile Data") {
                if profiles.pendingErase != nil {
                    Button("Resume Profile Erasure") { Task { await profiles.resumeErase() } }
                    if let error = profiles.eraseError { Text(error).foregroundStyle(.red) }
                } else {
                    Button("Erase This Profile’s Data", role: .destructive) {
                        eraseRequest = EraseRequest(profile: profiles.activeProfile)
                    }
                    if profiles.activeProfile.id != LocalLedgerProfile.personalID {
                        Button("Delete This Profile", role: .destructive) {
                            eraseRequest = EraseRequest(profile: profiles.activeProfile, removeProfile: true)
                        }
                    }
                }
            }
            if profiles.busy { ProgressView() }
        }
        .disabled(profiles.busy)
        .navigationTitle("Local Profiles")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $edit) { request in
            LocalProfileNameEditor(profile: request.profile)
        }
        .confirmationDialog("Erase Profile Data?", isPresented: Binding(
            get: { eraseRequest != nil }, set: { if !$0 { eraseRequest = nil } }
        ), titleVisibility: .visible, presenting: eraseRequest) { request in
            Button(request.removeProfile ? "Delete Profile" : "Erase Profile Data", role: .destructive) {
                Task {
                    do {
                        try await profiles.erase(request.profile, removeProfile: request.removeProfile)
                    } catch {
                        problem = String(localized: "Couldn't start profile erasure.")
                    }
                }
            }
        } message: { request in
            let profileName = AmountPrivacy.maskAmounts(in: request.profile.name, hidden: AmountPrivacy.isHidden)
            Text("Permanently erase local records and receipts in \(profileName). Backup copies in Files stay available.")
        }
        .alert("Local Profiles", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
            Button("OK", role: .cancel) { problem = nil }
        } message: {
            Text(problem ?? "")
        }
    }

    private func switchProfile(_ profile: LocalLedgerProfile) async {
        do {
            try await profiles.switchTo(profile)
        } catch {
            problem = String(localized: "Couldn't open the profile. Try switching again.")
        }
    }

    private func setShortcutProfile(_ id: String) {
        do {
            try profiles.shortcutUses(id)
        } catch {
            problem = String(localized: "Couldn't change the shortcut destination.")
        }
    }
}

private struct LocalProfileNameEditor: View {
    let profile: LocalLedgerProfile?
    @ObservedObject private var profiles = LocalProfilesStore.shared
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var problem: String?

    init(profile: LocalLedgerProfile?) {
        self.profile = profile
        _name = State(initialValue: profile?.name ?? "")
    }

    var body: some View {
        NavigationStack {
            Form {
                TextField("Profile name", text: $name)
                if let problem { Text(problem).foregroundStyle(.red) }
                if profiles.busy { ProgressView() }
            }
            .navigationTitle(profile == nil ? "Add Profile" : "Rename Profile")
            .navigationBarTitleDisplayMode(.inline)
            .interactiveDismissDisabled(profiles.busy)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.disabled(profiles.busy)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { Task { await save() } }
                        .disabled(profiles.busy || name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
                                  name.count > LocalProfilesStore.maxNameLength)
                }
            }
        }
    }

    private func save() async {
        do {
            if let profile {
                try profiles.rename(profile, name: name)
            } else {
                try await profiles.create(name: name)
            }
            dismiss()
        } catch {
            problem = (error as? LocalizedError)?.errorDescription ?? String(localized: "Couldn't save the profile.")
        }
    }
}
