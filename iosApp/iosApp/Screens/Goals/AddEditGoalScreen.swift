import Shared
import SwiftUI

/// A new goal, or a goal's own fields. Its currency is fixed once money was put toward it.
struct AddEditGoalScreen: View {
    @ObservedObject var viewModel: GoalsViewModel
    var editing: SharedGoalItem?
    var onSave: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var draft: GoalDraft
    @State private var currencies: [String] = []
    @State private var error: String?
    /// Made once per form, so saving twice can't add the goal twice.
    @State private var uid = UUID().uuidString

    init(viewModel: GoalsViewModel, editing: SharedGoalItem? = nil, onSave: @escaping () -> Void) {
        self.viewModel = viewModel
        self.editing = editing
        self.onSave = onSave
        _draft = State(initialValue: editing.map { GoalDraft(goal: $0) } ?? GoalDraft(currency: CurrencyManager.shared.displayCurrency))
    }

    /// Contributions are in the goal's currency, so it can't change once there are some.
    private var currencyLocked: Bool { (editing?.contributionCount ?? 0) > 0 }

    var body: some View {
        Form {
            Section {
                TextField("Name", text: $draft.name)
                    .textInputAutocapitalization(.sentences)
            }

            Section {
                HStack {
                    Picker("Currency", selection: $draft.currency) {
                        ForEach(currencies, id: \.self) { Text($0).tag($0) }
                    }
                    .labelsHidden()
                    .fixedSize()
                    .disabled(currencyLocked)
                    TextField("Target", text: $draft.targetText)
                        .keyboardType(.decimalPad)
                }
            } header: {
                Text("Target")
            } footer: {
                if let problem = draft.targetProblem {
                    Text(problem).foregroundStyle(.red)
                } else if currencyLocked {
                    Text("This goal has money in \(draft.currency), so its currency stays.")
                }
            }

            Section {
                TextField("0", text: $draft.alreadySavedText)
                    .keyboardType(.decimalPad)
            } header: {
                Text("Already Saved")
            } footer: {
                if let problem = draft.alreadySavedProblem {
                    Text(problem).foregroundStyle(.red)
                } else {
                    Text("Money you set aside before tracking this goal. Optional.")
                }
            }

            Section {
                Toggle("Target Date", isOn: $draft.hasDue.animation())
                if draft.hasDue {
                    DatePicker("Reach By", selection: $draft.due, displayedComponents: .date)
                }
            } footer: {
                Text("Goals track money you set aside. They don't add transactions or change account balances.")
            }
        }
        .navigationTitle(editing == nil ? "New Goal" : "Edit Goal")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button(editing == nil ? "Create" : "Save") { save() }
                    .disabled(!draft.canSave)
            }
        }
        .onAppear {
            currencies = GoalDraft.currencyOptions(
                display: CurrencyManager.shared.displayCurrency,
                accounts: viewModel.accountCurrencies(),
                current: draft.currency
            )
        }
        .alert("Couldn't Save Goal", isPresented: Binding(
            get: { error != nil },
            set: { if !$0 { error = nil } }
        )) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }

    private func save() {
        if let problem = viewModel.save(draft, editing: editing, uid: uid) {
            error = problem
            return
        }
        onSave()
        dismiss()
    }
}
