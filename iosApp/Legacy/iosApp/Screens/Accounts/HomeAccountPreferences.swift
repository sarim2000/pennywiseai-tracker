import Shared
import SwiftUI

struct HomeAccountPreferences: Codable, Sendable {
    static let storageKey = "homeAccountVisibility"

    struct Identity: Codable, Hashable, Sendable {
        let bankName: String
        let last4: String
        let currency: String

        init(_ account: SharedAccountItem) {
            self.init(bankName: account.bankName, last4: account.accountLast4, currency: account.currency)
        }

        init(bankName: String, last4: String, currency: String) {
            self.bankName = bankName
            self.last4 = last4
            self.currency = currency.uppercased()
        }

        var isValid: Bool {
            !bankName.isEmpty && bankName.utf8.count <= 200 && last4.utf8.count <= 20 &&
                currency.utf8.count == 3 && currency.utf8.allSatisfy { (65...90).contains($0) }
        }
    }

    var main: Identity?
    var hidden: Set<Identity> = []

    static func read(profileId: String, defaults: UserDefaults = .standard) -> Self {
        let key = LocalProfilePreferences.key(storageKey, profileId: profileId)
        return decode(defaults.data(forKey: key))
    }

    static func write(_ preferences: Self, profileId: String, defaults: UserDefaults = .standard) {
        guard let data = try? JSONEncoder().encode(preferences.validated()) else { return }
        defaults.set(data, forKey: LocalProfilePreferences.key(storageKey, profileId: profileId))
    }

    init() {}

    static func decode(_ data: Data?) -> Self {
        guard let data, data.count <= 256 * 1_024,
              let decoded = try? JSONDecoder().decode(Self.self, from: data) else { return Self() }
        return decoded.validated()
    }

    private func validated() -> Self {
        var clean = Self()
        clean.main = main.flatMap { $0.isValid ? $0 : nil }
        if hidden.count <= 1_000 { clean.hidden = Set(hidden.filter(\.isValid)) }
        if let main = clean.main { clean.hidden.remove(main) }
        return clean
    }

    func visible(_ accounts: [SharedAccountItem]) -> [SharedAccountItem] {
        let visible = accounts.filter { !hidden.contains(Identity($0)) }
        guard let main, let position = visible.firstIndex(where: { Identity($0) == main }) else { return visible }
        var ordered = visible
        let first = ordered.remove(at: position)
        ordered.insert(first, at: 0)
        return ordered
    }

    mutating func toggleHidden(_ account: SharedAccountItem) {
        let identity = Identity(account)
        if hidden.remove(identity) == nil {
            hidden.insert(identity)
            if main == identity { main = nil }
        }
    }

    mutating func toggleMain(_ account: SharedAccountItem) {
        let identity = Identity(account)
        main = main == identity ? nil : identity
        hidden.remove(identity)
    }

    mutating func move(_ source: Identity, to target: Identity, carryHidden: Bool) {
        guard source != target else { return }
        let wasHidden = hidden.remove(source) != nil
        if main == source {
            main = target
            hidden.remove(target)
        } else if carryHidden && wasHidden {
            hidden.insert(target)
        }
    }

    mutating func retainOnly(_ identities: Set<Identity>) {
        if let main, !identities.contains(main) { self.main = nil }
        hidden.formIntersection(identities)
    }

    /// Restrict exported or restored preferences to the accounts in that ledger.
    func scoped(to accounts: [SharedBackupAccount]) -> Self {
        var result = self
        result.retainOnly(Set(accounts.map { Identity(bankName: $0.bankName, last4: $0.accountLast4, currency: $0.currency) }))
        return result.validated()
    }
}

struct ProfileAccountCarousel: View {
    let accounts: [SharedAccountItem]
    @AppStorage private var saved: Data?

    init(accounts: [SharedAccountItem], profileId: String) {
        self.accounts = accounts
        _saved = AppStorage(LocalProfilePreferences.key(HomeAccountPreferences.storageKey, profileId: profileId))
    }

    var body: some View {
        let settings = HomeAccountPreferences.decode(saved)
        let visible = settings.visible(accounts)
        if !visible.isEmpty { AccountCarousel(accounts: visible) }
    }
}
