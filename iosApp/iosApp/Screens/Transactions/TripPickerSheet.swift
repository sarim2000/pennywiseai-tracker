import Shared
import SwiftUI

/// Puts a transaction in a trip, moves it to another, or takes it out. A row is in one trip at
/// most. Picking saves at once.
struct TripPickerSheet: View {
    let transactionId: Int64
    let currentTripId: Int64?
    let facade: PennyWiseSharedFacade
    var onSaved: () -> Void

    @ObservedObject private var themeManager = ThemeManager.shared
    @StateObject private var viewModel = TripsViewModel()
    @Environment(\.dismiss) private var dismiss
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false
    @State private var showingNewTrip = false
    @State private var errorMessage: String?
    /// One write per sheet: a second tap while it closes must not try again.
    @State private var saved = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(viewModel.trips) { trip in
                        row(trip.name, subtitle: TripDraft.datesLabel(of: trip), selected: trip.id == currentTripId) {
                            pick(trip.id)
                        }
                    }
                    Button {
                        showingNewTrip = true
                    } label: {
                        Label("New Trip", systemImage: "plus")
                    }
                } footer: {
                    Text("A transaction is in one trip at most. Picking another moves it.")
                }

                if currentTripId != nil {
                    Section {
                        Button(role: .destructive) {
                            pick(nil)
                        } label: {
                            Label("Remove from Trip", systemImage: "minus.circle")
                        }
                    }
                }
            }
            .navigationTitle("Trip")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
            .sheet(isPresented: $showingNewTrip) {
                NavigationStack {
                    AddEditTripScreen(viewModel: viewModel) { viewModel.loadTrips() }
                }
            }
            .alert("Can't Save", isPresented: Binding(
                get: { errorMessage != nil },
                set: { if !$0 { errorMessage = nil } }
            )) {
                Button("OK") { errorMessage = nil }
            } message: {
                if let errorMessage { Text(errorMessage) }
            }
        }
        // Sheets don't inherit the TabView's tint.
        .tint(themeManager.accentColor)
        .presentationDetents([.medium, .large])
        .onAppear { viewModel.loadTrips() }
    }

    private func row(_ name: String, subtitle: String?, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                // The name reads as text, not a link; the symbol keeps the tint.
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(TripLabels.name(name, hidden: hidden)).foregroundStyle(Color.primary)
                        if let subtitle {
                            Text(subtitle)
                                .font(AppTypography.caption)
                                .foregroundStyle(Color.secondary)
                        }
                    }
                } icon: {
                    Image(systemName: "airplane")
                }
                Spacer()
                if selected {
                    Image(systemName: "checkmark")
                        .foregroundStyle(.tint)
                        .accessibilityHidden(true)
                }
            }
        }
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func pick(_ tripId: Int64?) {
        guard !saved else { return }
        if tripId == currentTripId {
            dismiss()
            return
        }
        if let problem = facade.setTransactionTrip(transactionId: transactionId, tripId: tripId.map { KotlinLong(value: $0) }) {
            errorMessage = problem
            return
        }
        saved = true
        onSaved()
        dismiss()
    }
}
