import Shared
import SwiftUI

/// A new trip, or a trip's own fields. Its dates only suggest transactions to add.
struct AddEditTripScreen: View {
    @ObservedObject var viewModel: TripsViewModel
    var editing: SharedTripItem?
    var onSave: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var draft: TripDraft
    @State private var error: String?
    /// Made once per form, so saving twice can't add the trip twice.
    @State private var uid = UUID().uuidString

    init(viewModel: TripsViewModel, editing: SharedTripItem? = nil, onSave: @escaping () -> Void) {
        self.viewModel = viewModel
        self.editing = editing
        self.onSave = onSave
        _draft = State(initialValue: editing.map { TripDraft(trip: $0) } ?? TripDraft())
    }

    var body: some View {
        Form {
            Section {
                TextField("Name", text: $draft.name)
                    .textInputAutocapitalization(.words)
                TextField("Note (optional)", text: $draft.note, axis: .vertical)
                    .lineLimit(1...4)
            }

            Section {
                Toggle("Dates", isOn: $draft.hasDates.animation())
                if draft.hasDates {
                    DatePicker("First Day", selection: $draft.firstDay, displayedComponents: .date)
                    DatePicker("Last Day", selection: $draft.lastDay, in: draft.firstDay..., displayedComponents: .date)
                }
            } footer: {
                if let problem = draft.datesProblem {
                    Text(problem).foregroundStyle(.red)
                } else {
                    Text("With dates, you can add the transactions from those days in one go. Changing them later doesn't move any in or out.")
                }
            }
        }
        .navigationTitle(editing == nil ? "New Trip or Group" : "Edit Trip or Group")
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
        .alert("Couldn't Save Trip", isPresented: Binding(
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
