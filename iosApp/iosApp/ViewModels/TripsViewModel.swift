import Foundation
import Shared

extension SharedTripItem: @retroactive Identifiable {}

/// Trips: which transactions are in each and what they cost. Nothing here changes a transaction,
/// how it counts or a balance. Every write returns nil when saved, or the reason it wasn't.
@MainActor
final class TripsViewModel: ObservableObject {
    let facade = PennyWiseSharedFacade.companion.shared

    @Published var trips: [SharedTripItem] = []
    /// The trip a detail screen shows, and its transactions, newest first.
    @Published var trip: SharedTripItem?
    @Published var transactions: [SharedRecentTransactionItem] = []

    func loadTrips() {
        trips = facade.getTrips()
    }

    func loadTrip(id: Int64) {
        trip = facade.getTrip(id: id)
        transactions = trip == nil ? [] : facade.getTripTransactions(tripId: id)
    }

    func save(_ draft: TripDraft, editing: SharedTripItem?, uid: String) -> String? {
        let name = draft.name.trimmingCharacters(in: .whitespacesAndNewlines)
        let note = draft.note.trimmingCharacters(in: .whitespacesAndNewlines)
        let days = draft.days
        let start = days.map { KotlinLong(value: $0.first) }
        let end = days?.last.map { KotlinLong(value: $0) }
        let automatic = draft.hasDates && draft.automaticAssignment
        if let editing {
            return facade.updateTrip(
                id: editing.id, name: name, note: note.isEmpty ? nil : note,
                startEpochMillis: start, endEpochMillis: end, automaticAssignment: automatic
            )
        }
        return facade.createTrip(
            uid: uid, name: name, note: note.isEmpty ? nil : note,
            startEpochMillis: start, endEpochMillis: end, automaticAssignment: automatic
        )
    }

    func delete(_ trip: SharedTripItem) -> String? {
        facade.deleteTrip(id: trip.id) ? nil : String(localized: "This trip couldn't be deleted. Try again.")
    }

    /// Takes the row out of the trip; the transaction itself stays.
    func remove(_ row: SharedRecentTransactionItem, from tripId: Int64) -> String? {
        let result = facade.setTransactionTrip(transactionId: row.transactionId, tripId: nil)
        loadTrip(id: tripId)
        return result
    }

    /// Every ungrouped row for an undated group, or the trip's own date range.
    func candidates(for trip: SharedTripItem) async -> TripCandidates {
        let period = TripDraft.period(of: trip) ?? SpendingPeriod(startEpochMillis: .min, endEpochMillis: .max)
        let facade = facade
        return await Task.detached {
            TripCandidates(
                rows: facade.getTripCandidates(period: period),
                suggest: trip.startEpochMillis != nil,
                exclusions: Set(facade.getTripExcludedTransactionIds(tripId: trip.id).map(\.int64Value))
            )
        }.value
    }

    func stopAutomaticAssignment(tripId: Int64) -> String? {
        let result = facade.stopAutomaticTripAssignment(id: tripId)
        loadTrip(id: tripId)
        return result
    }

    /// Marks the trip's money out that isn't marked yet as waiting to be paid back, in one write.
    func markReimbursable(tripId: Int64) -> String? {
        let result = facade.markTripReimbursable(tripId: tripId)
        loadTrip(id: tripId)
        return result
    }

    func add(_ ids: [Int64], to tripId: Int64) -> String? {
        let result = facade.addTransactionsToTrip(tripId: tripId, transactionIds: ids.map { KotlinLong(value: $0) })
        loadTrip(id: tripId)
        return result
    }
}
