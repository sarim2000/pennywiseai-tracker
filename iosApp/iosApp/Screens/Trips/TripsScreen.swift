import Shared
import SwiftUI

/// Trips, newest first. Tap one for what it cost and its transactions.
struct TripsScreen: View {
    @StateObject private var viewModel = TripsViewModel()
    @State private var showingNewTrip = false
    @Environment(\.scenePhase) private var phase

    var body: some View {
        List {
            if viewModel.trips.isEmpty {
                EmptyStateView(
                    title: "No Trips or Groups Yet",
                    systemImage: "airplane",
                    message: "Group related transactions, or add dates to track a trip."
                ) {
                    Button("Add Trip or Group") { showingNewTrip = true }
                        .buttonStyle(.borderedProminent)
                }
                .listRowBackground(Color.clear)
            } else {
                let active = viewModel.trips.first { TripDraft.isAutomaticActive($0) }
                if let active {
                    Section {
                        tripLink(active)
                    } header: {
                        Label("Auto-adding trip spending", systemImage: "sparkles")
                    }
                }
                Section {
                    ForEach(viewModel.trips.filter { $0.id != active?.id }) { trip in
                        tripLink(trip)
                    }
                }
            }
        }
        .navigationTitle("Trips & Groups")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    showingNewTrip = true
                } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Add Trip or Group")
            }
        }
        // Also on the way back from a trip, which may have changed.
        .onAppear { viewModel.loadTrips() }
        .onChange(of: phase) { if $0 == .active { viewModel.loadTrips() } }
        .refreshable { viewModel.loadTrips() }
        .sheet(isPresented: $showingNewTrip) {
            NavigationStack {
                AddEditTripScreen(viewModel: viewModel) { viewModel.loadTrips() }
            }
        }
    }

    private func tripLink(_ trip: SharedTripItem) -> some View {
        NavigationLink {
            TripDetailScreen(tripId: trip.id)
        } label: {
            TripSummaryRow(trip: trip)
        }
    }
}

/// One trip at a glance: its name, its dates and what it cost.
struct TripSummaryRow: View {
    let trip: SharedTripItem
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.xs) {
            MaskedText(trip.name)
                .font(AppTypography.body)
                .lineLimit(2)
            if let dates = TripDraft.datesLabel(of: trip) {
                Text(dates)
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            }
            let spent = TripLabels.spent(trip, hidden: hidden)
            Text(spent)
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
                .accessibilityLabel(AmountPrivacy.spoken(spent))
        }
        .padding(.vertical, AppSpacing.xs)
        .accessibilityElement(children: .combine)
    }
}

enum TripLabels {
    /// A trip's name can carry a figure ("Hotel 120"): its numbers are masked while amounts are hidden.
    static func name(_ name: String, hidden: Bool) -> String {
        AmountPrivacy.maskAmounts(in: name, hidden: hidden)
    }

    /// "JOD 300.050 · USD 25.00 spent", a figure per currency, or how many rows when nothing counts.
    static func spent(_ trip: SharedTripItem, hidden: Bool) -> String {
        guard !trip.spent.isEmpty else { return count(Int(trip.transactionCount)) }
        return trip.spent
            .map { AmountPrivacy.display(minorUnits: $0.amountMinor, currency: $0.currency, hidden: hidden) }
            .joined(separator: " · ") + String(localized: " spent")
    }

    static func count(_ n: Int) -> String {
        if n == 0 { return String(localized: "No transactions yet") }
        return n == 1 ? String(localized: "1 transaction") : String(localized: "\(n) transactions")
    }
}
