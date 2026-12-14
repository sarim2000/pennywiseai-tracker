import Shared
import SwiftUI

/// One trip: what it cost in each currency, and the transactions in it.
struct TripDetailScreen: View {
    let tripId: Int64
    @StateObject private var viewModel = TripsViewModel()
    @State private var showingAdd = false
    @State private var showingEdit = false
    @State private var showingDelete = false
    /// How many rows "Mark All as Reimbursable" is asking about, captured when it opened.
    @State private var markingCount: Int?
    @State private var error: String?
    @State private var loaded = false
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Group {
            if let trip = viewModel.trip {
                content(trip)
            } else if loaded {
                EmptyStateView(title: "Trip Not Found", systemImage: "airplane", message: "It may have been deleted.")
            } else {
                ProgressView()
            }
        }
        .navigationTitle(viewModel.trip.map { TripLabels.name($0.name, hidden: hidden) } ?? String(localized: "Trip"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let trip = viewModel.trip {
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Button {
                            showingEdit = true
                        } label: {
                            Label("Edit", systemImage: "pencil")
                        }
                        if trip.automaticAssignment {
                            Button {
                                error = viewModel.stopAutomaticAssignment(tripId: tripId)
                            } label: {
                                Label("Stop Automatic Assignment", systemImage: "pause.circle")
                            }
                        }
                        // Only the trip's money out that isn't marked yet; income and transfers aren't.
                        let markable = Reimbursements.shared.markable(rows: viewModel.transactions).count
                        if markable > 0 {
                            Button {
                                markingCount = markable
                            } label: {
                                Label("Mark All as Reimbursable", systemImage: "clock.arrow.circlepath")
                            }
                        }
                        Button(role: .destructive) {
                            showingDelete = true
                        } label: {
                            Label("Delete", systemImage: "trash")
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                    .accessibilityLabel("More")
                }
            }
        }
        .onAppear {
            viewModel.loadTrip(id: tripId)
            loaded = true
        }
        .sheet(isPresented: $showingAdd) {
            if let trip = viewModel.trip {
                AddTripTransactionsSheet(trip: trip, viewModel: viewModel)
            }
        }
        .sheet(isPresented: $showingEdit) {
            if let trip = viewModel.trip {
                NavigationStack {
                    AddEditTripScreen(viewModel: viewModel, editing: trip) { viewModel.loadTrip(id: tripId) }
                }
            }
        }
        .confirmationDialog(
            ReimbursementState.markAllTitle(markingCount ?? 0),
            isPresented: Binding(get: { markingCount != nil }, set: { if !$0 { markingCount = nil } }),
            titleVisibility: .visible
        ) {
            Button("Mark as Reimbursable") {
                markingCount = nil
                error = viewModel.markReimbursable(tripId: tripId)
            }
            Button("Cancel", role: .cancel) { markingCount = nil }
        } message: {
            Text("They'll wait in Reimbursements until you mark them paid back. How they count doesn't change, "
                + "and income and expenses already marked stay as they are.")
        }
        .alert("Delete Trip?", isPresented: $showingDelete) {
            Button("Delete", role: .destructive) {
                guard let trip = viewModel.trip else { return }
                if let problem = viewModel.delete(trip) { error = problem } else { dismiss() }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("The transactions in it stay as they are.")
        }
        .alert("Couldn't Update Trip", isPresented: Binding(
            get: { error != nil },
            set: { if !$0 { error = nil } }
        )) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }

    private func content(_ trip: SharedTripItem) -> some View {
        List {
            Section {
                summary(trip)
            } footer: {
                if trip.startEpochMillis == nil {
                    Text("Add any ungrouped transactions here. Choose dates when you want to narrow the list to a trip.")
                }
            }

            if !viewModel.transactions.isEmpty {
                Section("Transactions") {
                    ForEach(viewModel.transactions, id: \.transactionId) { row in
                        NavigationLink {
                            TransactionDetailView(
                                transactionId: row.transactionId,
                                facade: viewModel.facade,
                                onUpdate: { viewModel.loadTrip(id: tripId) }
                            )
                        } label: {
                            TransactionRow(item: row, isCard: false)
                        }
                        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                            Button {
                                error = viewModel.remove(row, from: tripId)
                            } label: {
                                Label("Remove", systemImage: "minus.circle")
                            }
                            .tint(.orange)
                        }
                    }
                }
            }
        }
    }

    private func summary(_ trip: SharedTripItem) -> some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text("Spent")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                if trip.spent.isEmpty {
                    Text("Nothing yet")
                        .font(AppTypography.title)
                        .foregroundStyle(.secondary)
                } else {
                    // One figure per currency, never added together.
                    ForEach(trip.spent, id: \.currency) { line in
                        MoneyText(minorUnits: line.amountMinor, currency: line.currency)
                            .font(AppTypography.amountLarge)
                    }
                }
            }

            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                if let dates = TripDraft.datesLabel(of: trip) {
                    Label(dates, systemImage: "calendar")
                }
                if TripDraft.isAutomaticActive(trip) {
                    Label("Auto-adding trip spending", systemImage: "sparkles")
                        .foregroundStyle(.tint)
                } else if trip.automaticAssignment {
                    Label("Automatic assignment enabled", systemImage: "sparkles")
                }
                Text(TripLabels.count(Int(trip.transactionCount)))
                if let note = trip.note, !note.isEmpty {
                    MaskedText(note)
                }
            }
            .font(AppTypography.caption)
            .foregroundStyle(.secondary)

            Button {
                showingAdd = true
            } label: {
                Label(trip.startEpochMillis == nil ? "Add Transactions" : "Add from These Dates", systemImage: "plus")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.large)
        }
        .padding(.vertical, AppSpacing.sm)
    }
}

/// The transactions from a trip's days that aren't in a trip yet, to add in one go. Spending and
/// refunds start ticked. Transfers aren't offered: they aren't spending.
struct AddTripTransactionsSheet: View {
    let trip: SharedTripItem
    @ObservedObject var viewModel: TripsViewModel

    @ObservedObject private var themeManager = ThemeManager.shared
    @Environment(\.dismiss) private var dismiss
    @State private var candidates = TripCandidates(rows: [])
    @State private var search = ""
    @State private var loaded = false
    @State private var error: String?
    /// One write per sheet: a second tap while it closes must not try again.
    @State private var saved = false

    private var filteredRows: [SharedRecentTransactionItem] {
        let value = search.trimmingCharacters(in: .whitespacesAndNewlines)
        return value.isEmpty ? candidates.rows : candidates.rows.filter {
            $0.merchantName.localizedCaseInsensitiveContains(value) || $0.category.localizedCaseInsensitiveContains(value)
        }
    }

    var body: some View {
        NavigationStack {
            List {
                if !loaded {
                    ProgressView()
                } else if candidates.rows.isEmpty {
                    EmptyStateView(
                        title: "Nothing to Add",
                        systemImage: "tray",
                        message: "No ungrouped transactions are available."
                    )
                    .listRowBackground(Color.clear)
                } else if filteredRows.isEmpty {
                    Text("No transactions match your search.")
                        .foregroundStyle(.secondary)
                } else {
                    Section {
                        ForEach(filteredRows, id: \.transactionId) { row in
                            Button {
                                candidates.toggle(row)
                            } label: {
                                HStack(spacing: AppSpacing.sm) {
                                    Image(systemName: candidates.isSelected(row) ? "checkmark.circle.fill" : "circle")
                                        .font(.title3)
                                        .foregroundStyle(candidates.isSelected(row) ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                                        .accessibilityHidden(true)
                                    TransactionRow(item: row, isCard: false)
                                }
                            }
                            .buttonStyle(.plain)
                            .accessibilityAddTraits(candidates.isSelected(row) ? .isSelected : [])
                        }
                    } header: {
                        if let dates = TripDraft.datesLabel(of: trip) { Text(dates) }
                    } footer: {
                        Text("A grouped transaction can be moved from its details.")
                    }
                }
            }
            .navigationTitle("Add Transactions")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $search, prompt: "Merchant or category")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(candidates.selected.isEmpty ? "Add" : "Add \(candidates.selected.count)", action: add)
                        .disabled(candidates.selected.isEmpty || saved)
                }
            }
            .alert("Couldn't Add", isPresented: Binding(
                get: { error != nil },
                set: { if !$0 { error = nil } }
            )) {
                Button("OK") { error = nil }
            } message: {
                Text(error ?? "")
            }
        }
        // Sheets don't inherit the TabView's tint.
        .tint(themeManager.accentColor)
        .task {
            guard !loaded else { return }
            let draft = await viewModel.candidates(for: trip)
            guard !Task.isCancelled else { return }
            candidates = draft
            loaded = true
        }
    }

    private func add() {
        guard !saved else { return }
        if let problem = viewModel.add(candidates.selectedIds, to: trip.id) {
            error = problem
            return
        }
        saved = true
        dismiss()
    }
}
