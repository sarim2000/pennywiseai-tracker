import Shared
import SwiftUI

/// Money put toward a goal, or taken back out, always in the goal's currency.
struct AddGoalMoneySheet: View {
    let goal: SharedGoalItem
    @ObservedObject var viewModel: GoalsViewModel

    @Environment(\.dismiss) private var dismiss
    @State private var draft: GoalContributionDraft
    @State private var error: String?
    /// Made once per sheet, so a second tap on Save adds nothing.
    @State private var uid = UUID().uuidString

    init(goal: SharedGoalItem, viewModel: GoalsViewModel) {
        self.goal = goal
        self.viewModel = viewModel
        _draft = State(initialValue: GoalContributionDraft(currency: goal.currency, savedMinor: goal.savedMinor))
    }

    var body: some View {
        Form {
            // Nothing to take out of an empty goal.
            if goal.savedMinor > 0 {
                Section {
                    Picker("Direction", selection: $draft.direction) {
                        ForEach(GoalContributionDraft.Direction.allCases) { Text($0.rawValue).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets())
                }
            }

            Section {
                HStack {
                    Text(goal.currency)
                        .foregroundStyle(.secondary)
                    TextField("0.00", text: $draft.amountText)
                        .keyboardType(.decimalPad)
                        .font(.title2.bold())
                }
            } header: {
                Text("Amount")
            } footer: {
                if let problem = draft.problem {
                    Text(problem).foregroundStyle(.red)
                } else {
                    Text("This updates the goal only. It doesn't add a transaction or change an account balance.")
                }
            }

            Section {
                DatePicker("Date", selection: $draft.date, in: ...Date(), displayedComponents: .date)
                TextField("Note", text: $draft.note)
            }
        }
        .navigationTitle(draft.direction == .add ? "Add Money" : "Take Out Money")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") { save() }
                    .disabled(!draft.canSave)
            }
        }
        .alert("Couldn't Save", isPresented: Binding(
            get: { error != nil },
            set: { if !$0 { error = nil } }
        )) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }

    private func save() {
        if let problem = viewModel.addMoney(draft, goalId: goal.id, uid: uid) {
            error = problem
            return
        }
        dismiss()
    }
}
