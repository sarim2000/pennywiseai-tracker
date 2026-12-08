import Foundation
import Shared

extension SharedGoalItem: @retroactive Identifiable {}
extension SharedGoalContributionItem: @retroactive Identifiable {}

/// Savings goals. Goal tracking only: nothing here adds a transaction or moves an account balance.
/// Every write returns nil when saved, or the reason it wasn't.
@MainActor
final class GoalsViewModel: ObservableObject {
    let facade = PennyWiseSharedFacade.companion.shared
    var planning: PlanningLinks { facade.planningLinks() }

    @Published var goals: [SharedGoalItem] = []
    /// The goal a detail screen shows, and what was put toward it, newest first.
    @Published var goal: SharedGoalItem?
    @Published var contributions: [SharedGoalContributionItem] = []

    var openGoals: [SharedGoalItem] { goals.filter { !$0.isArchived } }
    var archivedGoals: [SharedGoalItem] { goals.filter(\.isArchived) }

    func loadGoals() {
        goals = facade.getGoals()
    }

    func loadGoal(id: Int64) {
        goal = facade.getGoal(id: id)
        contributions = facade.getGoalContributions(goalId: id)
    }

    /// The currencies a person uses on their accounts, for the goal's currency menu.
    func accountCurrencies() -> [String] {
        facade.getAllAccounts().map(\.currency)
    }

    func save(_ draft: GoalDraft, editing: SharedGoalItem?, uid: String) -> String? {
        guard let target = draft.targetMinor, let alreadySaved = draft.alreadySavedMinor else {
            return AmountFormatter.invalidAmountMessage
        }
        let name = draft.name.trimmingCharacters(in: .whitespacesAndNewlines)
        let due = draft.dueDay.map { KotlinLong(value: $0.epochMillis) }
        if let editing {
            return facade.updateGoal(
                id: editing.id, name: name, targetMinor: target, currency: draft.currency,
                alreadySavedMinor: alreadySaved, dueEpochMillis: due
            )
        }
        return facade.createGoal(
            uid: uid, name: name, targetMinor: target, currency: draft.currency,
            alreadySavedMinor: alreadySaved, dueEpochMillis: due
        )
    }

    func addMoney(_ draft: GoalContributionDraft, goalId: Int64, uid: String) -> String? {
        guard let amount = draft.signedMinor else { return AmountFormatter.invalidAmountMessage }
        let note = draft.note.trimmingCharacters(in: .whitespacesAndNewlines)
        let result = facade.addGoalContribution(
            uid: uid, goalId: goalId, amountMinor: amount, currency: draft.currency,
            occurredAtEpochMillis: draft.date.epochMillis, note: note.isEmpty ? nil : note
        )
        loadGoal(id: goalId)
        return result
    }

    func deleteContribution(_ contribution: SharedGoalContributionItem) -> String? {
        let result = facade.deleteGoalContribution(id: contribution.id)
        loadGoal(id: contribution.goalId)
        return result
    }

    func setArchived(_ goal: SharedGoalItem, _ archived: Bool) -> String? {
        let saved = facade.setGoalArchived(id: goal.id, archived: archived)
        loadGoal(id: goal.id)
        if saved { return nil }
        return archived
            ? String(localized: "This goal couldn't be archived. Try again.")
            : String(localized: "This goal couldn't be restored. Try again.")
    }

    func delete(_ goal: SharedGoalItem) -> String? {
        facade.deleteGoal(id: goal.id) ? nil : String(localized: "This goal couldn't be deleted. Try again.")
    }
}
