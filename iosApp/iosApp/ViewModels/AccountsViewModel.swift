import Foundation
import Shared

class AccountsViewModel: ObservableObject {
    let facade = PennyWiseSharedFacade.companion.shared

    @Published var accounts: [SharedAccountItem] = []
    @Published var cards: [SharedCardItem] = []
    /// One net figure per currency; card outstanding is subtracted (it's debt).
    @Published var totals: [CurrencyTotal] = []
    @Published var detailTransactions: [SharedRecentTransactionItem] = []
    @Published private(set) var homePreferences = HomeAccountPreferences()

    func loadAccounts() {
        accounts = facade.getAllAccounts()
        cards = facade.getAllCards()
        totals = MoneyTotals.shared.accountTotals(accounts: accounts)
        homePreferences = HomeAccountPreferences.read(profileId: facade.profileId)
    }

    func loadAccountTransactions(bankName: String, accountLast4: String) {
        detailTransactions = facade.getAccountTransactions(
            bankName: bankName,
            accountLast4: accountLast4
        )
    }

    func createAccount(
        bankName: String,
        accountLast4: String,
        accountType: String,
        balanceMinor: Int64,
        currency: String
    ) -> Bool {
        let success = facade.createAccount(
            bankName: bankName,
            accountLast4: accountLast4,
            accountType: accountType,
            balanceMinor: balanceMinor,
            currency: currency
        )
        if success { loadAccounts() }
        return success
    }

    func deleteAccount(bankName: String, accountLast4: String) {
        let deleted = accounts.first { $0.bankName == bankName && $0.accountLast4 == accountLast4 }
        if facade.deleteAccount(bankName: bankName, accountLast4: accountLast4), let deleted {
            let identity = HomeAccountPreferences.Identity(deleted)
            homePreferences.hidden.remove(identity)
            if homePreferences.main == identity { homePreferences.main = nil }
            HomeAccountPreferences.write(homePreferences, profileId: facade.profileId)
        }
        loadAccounts()
    }

    func deleteCard(cardId: Int64) {
        _ = facade.deleteCard(cardId: cardId)
        loadAccounts()
    }

    func toggleHomeVisibility(_ account: SharedAccountItem) {
        homePreferences.toggleHidden(account)
        HomeAccountPreferences.write(homePreferences, profileId: facade.profileId)
    }

    func toggleMainAccount(_ account: SharedAccountItem) {
        homePreferences.toggleMain(account)
        HomeAccountPreferences.write(homePreferences, profileId: facade.profileId)
    }

    func moveHomePreferences(
        from account: SharedAccountItem, to bankName: String, last4: String, currency: String, carryHidden: Bool
    ) {
        homePreferences = HomeAccountPreferences.read(profileId: facade.profileId)
        homePreferences.move(
            HomeAccountPreferences.Identity(account),
            to: HomeAccountPreferences.Identity(bankName: bankName, last4: last4, currency: currency),
            carryHidden: carryHidden
        )
        HomeAccountPreferences.write(homePreferences, profileId: facade.profileId)
    }
}
