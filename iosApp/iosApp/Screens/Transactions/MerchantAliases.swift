import Shared
import SwiftUI

@MainActor
final class MerchantAliasStore: ObservableObject {
    private static var stores: [String: MerchantAliasStore] = [:]
    static var shared: MerchantAliasStore { forProfile(PennyWiseSharedFacade.companion.shared.profileId) }

    // Match SQLite's binary key equality, including differently composed Unicode strings.
    @Published private var aliases: [Data: String] = [:]
    private var loaded = false
    private var request: UUID?
    private let facade: PennyWiseSharedFacade

    private init(facade: PennyWiseSharedFacade) { self.facade = facade }

    static func forProfile(_ profileID: String) -> MerchantAliasStore {
        let facade = PennyWiseSharedFacade.companion.facadeForProfile(profileId: profileID)
        if let store = stores[profileID], store.facade === facade { return store }
        let store = MerchantAliasStore(facade: facade)
        stores[profileID] = store
        return store
    }

    static func refreshAfterReviewedCommit(facade: PennyWiseSharedFacade) async {
        guard facade.isCurrentProfileScope, let store = stores[facade.profileId], store.facade === facade else { return }
        await store.reloadAfterRestore()
    }

    static func eraseCachedProfile(_ profileID: String) {
        let store = stores.removeValue(forKey: profileID)
        store?.aliases = [:]
        store?.request = nil
    }

    func alias(for merchant: String) -> String? {
        aliases[Self.displayKey(merchant)]
    }

    func displayName(for merchant: String) -> String {
        alias(for: merchant) ?? merchant
    }

    func displayName(for transaction: SharedRecentTransactionItem) -> String {
        transaction.transactionType == "TRANSFER" ? transaction.merchantName : displayName(for: transaction.merchantName)
    }

    func matches(_ transaction: SharedRecentTransactionItem, query: String) -> Bool {
        transaction.merchantName.localizedCaseInsensitiveContains(query) ||
            displayName(for: transaction).localizedCaseInsensitiveContains(query)
    }

    func loadIfNeeded() async {
        if !loaded && request == nil { await reload() }
    }

    @discardableResult
    func reload() async -> Bool {
        let token = UUID()
        request = token
        defer { if request == token { request = nil } }
        do {
            let rows = try await facade.listMerchantAliases()
            if request == token, !Task.isCancelled {
                aliases = Dictionary(uniqueKeysWithValues: rows.map { (Data($0.merchantKey.utf8), $0.alias) })
                loaded = true
            }
            return true
        } catch {
            return false
        }
    }

    func save(_ alias: String?, for merchant: String) async throws {
        try await facade.setMerchantDisplayAlias(merchantName: merchant, alias: alias)
        // Show the committed edit immediately, even if the follow-up read is interrupted.
        request = nil
        aliases[Self.displayKey(merchant)] = alias.flatMap {
            MerchantAliasNames.shared.validatedAlias(value: $0)
        }
        await reload()
    }

    func reloadAfterRestore() async {
        aliases = [:]
        loaded = false
        await reload()
    }

    private static func displayKey(_ merchant: String) -> Data {
        Data(MerchantAliasNames.shared.key(merchant: merchant).utf8)
    }
}

struct MerchantAliasEditor: View {
    let merchant: String
    @ObservedObject private var store = MerchantAliasStore.shared
    @Environment(\.dismiss) private var dismiss
    @State private var alias = ""
    @State private var loaded = false
    @State private var saving = false
    @State private var failure: String?

    private var validAlias: String? { MerchantAliasNames.shared.validatedAlias(value: alias) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    MaskedText(merchant)
                    TextField("Display name", text: $alias)
                        .disabled(!loaded || saving)
                } footer: {
                    Text("The display name applies to existing and future transactions with this merchant name.")
                    if !alias.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, validAlias == nil {
                        Text("Use at most \(MerchantAliasNames.shared.MAX_ALIAS_LENGTH) characters.")
                            .foregroundStyle(.red)
                    }
                }
                if loaded, store.alias(for: merchant) != nil {
                    Section {
                        Button("Remove Display Name", role: .destructive) { save(nil) }
                            .disabled(saving)
                    }
                }
                if let failure {
                    Section { Text(failure).foregroundStyle(.red) }
                }
            }
            .navigationTitle("Merchant Display Name")
            .navigationBarTitleDisplayMode(.inline)
            .interactiveDismissDisabled(saving)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.disabled(saving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { save(validAlias) }
                        .disabled(!loaded || saving || validAlias == nil)
                }
            }
            .task {
                if await store.reload() {
                    alias = store.alias(for: merchant) ?? ""
                    loaded = true
                } else {
                    failure = String(localized: "Couldn't load this merchant's display name.")
                }
            }
        }
    }

    private func save(_ value: String?) {
        guard loaded, !saving else { return }
        saving = true
        failure = nil
        Task {
            defer { saving = false }
            do {
                try await store.save(value, for: merchant)
                dismiss()
            } catch {
                failure = String(localized: "Couldn't save this merchant's display name.")
            }
        }
    }
}
