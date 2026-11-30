import Shared
import SwiftUI

/// Trips, newest first. Tap one for what it cost and its transactions.
struct TripsScreen: View {
    @StateObject private var viewModel = TripsViewModel()
    @State private var showingNewTrip = false

    var body: some View {
        List {
            if viewModel.trips.isEmpty {
                EmptyStateView(
                    title: "No Trips Yet",
                    systemImage: "airplane",
                    message: "Group what you spend on a trip to see what it cost, in each currency you paid in."
                ) {
                    Button("Add Trip") { showingNewTrip = true }
                        .buttonStyle(.borderedProminent)
                }
                .listRowBackground(Color.clear)
            } else {
                Section {
                    ForEach(viewModel.trips) { trip in
                        NavigationLink {
                            TripDetailScreen(tripId: trip.id)
                        } label: {
                            TripSummaryRow(trip: trip)
                        }
                    }
                }
            }
        }
        .navigationTitle("Trips")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    showingNewTrip = true
                } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Add Trip")
            }
        }
        // Also on the way back from a trip, which may have changed.
        .onAppear { viewModel.loadTrips() }
        .refreshable { viewModel.loadTrips() }
        .sheet(isPresented: $showingNewTrip) {
            NavigationStack {
                AddEditTripScreen(viewModel: viewModel) { viewModel.loadTrips() }
            }
        }
    }
}

/// One trip at a glance: its name, its dates and what it cost.
struct TripSummaryRow: View {
    let trip: SharedTripItem
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.xs) {
            Text(TripLabels.name(trip.name, hidden: hidden))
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
            .joined(separator: " · ") + " spent"
    }

    static func count(_ n: Int) -> String {
        n == 0 ? "No transactions yet" : "\(n) transaction\(n == 1 ? "" : "s")"
    }
}
