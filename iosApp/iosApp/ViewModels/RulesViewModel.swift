import Foundation
import Shared

class RulesViewModel: ObservableObject {
    private let facade = PennyWiseSharedFacade.companion.shared

    @Published var rules: [SharedRuleItem] = []
    @Published var categories: [String] = []
    @Published private(set) var accountRuleValues: [String] = []
    @Published private(set) var ruleUsage: [String: Int32]?

    var isActiveLedger: Bool {
        facade.isCurrentProfileScope && facade.profileId == PennyWiseSharedFacade.companion.shared.profileId
    }

    func loadRules() {
        rules = facade.getAllRules()
    }

    @MainActor
    func loadRuleUsage() async {
        guard facade.isCurrentProfileScope else { return }
        do {
            let usage = try await facade.ruleUsage()
            guard !Task.isCancelled, facade.isCurrentProfileScope,
                  facade.profileId == PennyWiseSharedFacade.companion.shared.profileId else { return }
            ruleUsage = Dictionary(uniqueKeysWithValues: usage.map { ($0.ruleId, $0.count) })
        } catch {
            if !Task.isCancelled { ruleUsage = nil }
        }
    }

    func loadCategories() {
        categories = facade.getAllCategories().map { $0.name }
    }

    @MainActor
    func loadAccountsForRules() async {
        let ledger = facade
        let accounts = await Task.detached { ledger.getAllAccounts() }.value
        guard !Task.isCancelled, ledger.isCurrentProfileScope,
              ledger.profileId == PennyWiseSharedFacade.companion.shared.profileId else { return }
        let ignored = BankMessagePreferences.ignoredAccounts(profileID: ledger.profileId)
        let values = accounts.compactMap { account -> String? in
            guard !ignored.contains(where: {
                $0.bankName.caseInsensitiveCompare(account.bankName) == .orderedSame && $0.accountLast4 == account.accountLast4
            }) else { return nil }
            return SharedRuleEvaluator.shared.accountConditionValue(bankName: account.bankName, accountLast4: account.accountLast4)
        }
        var seen = Set<String>()
        accountRuleValues = values.sorted().filter { seen.insert($0.lowercased()).inserted }
    }

    func createRule(
        name: String,
        conditionsJson: String,
        actionsJson: String,
        priority: Int32
    ) -> Bool {
        let success = facade.createRule(
            name: name,
            conditionsJson: conditionsJson,
            actionsJson: actionsJson,
            priority: priority
        )
        if success {
            loadRules()
        }
        return success
    }

    func updateRule(
        id: String,
        name: String,
        conditionsJson: String,
        actionsJson: String,
        isEnabled: Bool,
        priority: Int32
    ) -> Bool {
        let success = facade.updateRule(
            id: id,
            name: name,
            conditionsJson: conditionsJson,
            actionsJson: actionsJson,
            isEnabled: isEnabled,
            priority: priority
        )
        if success {
            loadRules()
        }
        return success
    }

    func toggleRule(id: String, isEnabled: Bool) -> Bool {
        let success = facade.toggleRule(id: id, isEnabled: isEnabled)
        if success {
            loadRules()
        }
        return success
    }

    func deleteRule(id: String) -> Bool {
        let success = facade.deleteRule(id: id)
        if success {
            loadRules()
        }
        return success
    }
}
