import Shared
import SwiftUI

/// Money put toward a goal, or taken back out, always in the goal's currency.
struct AddGoalMoneySheet: View {
    let goal: SharedGoalItem
    @ObservedObject var viewModel: GoalsViewModel

    @Environment(\.dismiss) private var dismiss
    @State private var draft: GoalContributionDraft
    @State private var error: String?
    @State private var source: PlanningLinkCandidate?
    @State private var saving = false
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
                        ForEach(GoalContributionDraft.Direction.allCases) { Text(LocalizedStringKey($0.rawValue)).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets())
                }
            }

            if draft.direction == .add {
                Section {
                    NavigationLink {
                        PlanningTransactionPicker(
                            load: { try await viewModel.planning.goalCandidates(goalId: goal.id) },
                            onSelect: selectSource
                        )
                    } label: {
                        PlanningSourceLabel(source: source)
                    }
                    if source != nil {
                        Button("Clear Selection") { source = nil }
                    }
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
                if let problem = amountProblem {
                    Text(problem).foregroundStyle(.red)
                } else if source != nil {
                    Text("Choose how much of the transaction to put toward this goal.")
                } else {
                    Text("Record a manual contribution or withdrawal for this goal.")
                }
            }

            Section {
                if let source, draft.direction == .add {
                    LabeledContent("Date", value: Date(epochMillis: source.transaction.occurredAtEpochMillis)
                        .formatted(date: .abbreviated, time: .omitted))
                } else {
                    DatePicker("Date", selection: $draft.date, in: ...Date(), displayedComponents: .date)
                }
                TextField("Note", text: $draft.note)
            }
        }
        .navigationTitle(draft.direction == .add ? "Add Money" : "Take Out Money")
        .navigationBarTitleDisplayMode(.inline)
        .interactiveDismissDisabled(saving)
        .onChange(of: draft.direction) { if $0 == .takeOut { source = nil } }
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }.disabled(saving)
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") { save() }
                    .disabled(!draft.canSave || amountProblem != nil || saving)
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

    private var amountProblem: String? {
        if let source, let amount = draft.signedMinor, amount > source.availableMinor {
            return String(localized: "That exceeds this transaction’s available share.")
        }
        return draft.problem
    }

    private func selectSource(_ candidate: PlanningLinkCandidate) {
        source = candidate
        let toGo = goal.targetMinor > goal.savedMinor ? goal.targetMinor - goal.savedMinor : candidate.availableMinor
        draft.amountText = AmountFormatter.editText(minorUnits: min(toGo, candidate.availableMinor), currency: goal.currency)
    }

    private func save() {
        if let source, let amount = draft.signedMinor, draft.direction == .add {
            saving = true
            Task {
                defer { saving = false }
                do {
                    if let problem = try await viewModel.planning.addGoalContribution(
                        uid: uid, goalId: goal.id, transactionId: source.transaction.transactionId,
                        amountMinor: amount, note: draft.note
                    ) {
                        error = problem
                    } else {
                        viewModel.loadGoal(id: goal.id)
                        dismiss()
                    }
                } catch {
                    self.error = String(localized: "Couldn’t save the contribution.")
                }
            }
            return
        }
        if let problem = viewModel.addMoney(draft, goalId: goal.id, uid: uid) {
            error = problem
            return
        }
        dismiss()
    }
}

struct PlanningSourceLabel: View {
    let source: PlanningLinkCandidate?
    @ObservedObject private var merchantAliases = MerchantAliasStore.shared

    var body: some View {
        if let source {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                MaskedText(merchantAliases.displayName(for: source.transaction))
                MoneyText(minorUnits: source.availableMinor, currency: source.transaction.currency, suffix: String(localized: " available"))
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            }
        } else {
            Label("Link Existing Transaction", systemImage: "link")
        }
    }
}

struct PlanningTransactionPicker: View {
    let load: () async throws -> [PlanningLinkCandidate]
    let onSelect: (PlanningLinkCandidate) -> Void
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var merchantAliases = MerchantAliasStore.shared
    @State private var candidates: [PlanningLinkCandidate]?
    @State private var error = false
    @State private var search = ""

    var body: some View {
        List {
            if error {
                Text("Couldn’t load transactions.")
            } else if let candidates {
                let filtered = filter(candidates)
                if candidates.isEmpty {
                    Text("No eligible transactions in this currency have an available share.")
                        .foregroundStyle(.secondary)
                } else if filtered.isEmpty {
                    Text("No transactions match your search.")
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(filtered, id: \.transaction.transactionId) { candidate in
                        Button {
                            onSelect(candidate)
                            dismiss()
                        } label: {
                            HStack(spacing: AppSpacing.sm) {
                                VStack(alignment: .leading, spacing: AppSpacing.xs) {
                                    MaskedText(merchantAliases.displayName(for: candidate.transaction))
                                    Text(Date(epochMillis: candidate.transaction.occurredAtEpochMillis), style: .date)
                                        .font(AppTypography.caption)
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                MoneyText(
                                    minorUnits: candidate.availableMinor,
                                    currency: candidate.transaction.currency,
                                    suffix: " available"
                                )
                                .font(AppTypography.amountSmall)
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Choose Transaction")
        .searchable(text: $search, prompt: "Merchant or category")
        .task { await merchantAliases.loadIfNeeded() }
        .task {
            do {
                candidates = try await load()
            } catch {
                if !Task.isCancelled { self.error = true }
            }
        }
    }

    private func filter(_ rows: [PlanningLinkCandidate]) -> [PlanningLinkCandidate] {
        let query = search.trimmingCharacters(in: .whitespacesAndNewlines)
        return query.isEmpty ? rows : rows.filter {
            merchantAliases.matches($0.transaction, query: query) ||
                $0.transaction.category.localizedCaseInsensitiveContains(query)
        }
    }
}
