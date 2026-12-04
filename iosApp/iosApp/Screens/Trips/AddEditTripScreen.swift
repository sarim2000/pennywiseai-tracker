import Shared
import SwiftUI

/// Creates or edits a dated trip or an undated group.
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
                    DatePicker("First Day", selection: Binding(get: { draft.firstDay }, set: { date in
                        draft.firstDay = date
                        if draft.lastDay < date { draft.lastDay = date }
                    }), displayedComponents: .date)
                    Toggle("Set Last Day", isOn: $draft.hasLastDay.animation())
                    if draft.hasLastDay {
                        DatePicker("Last Day", selection: $draft.lastDay, in: draft.firstDay..., displayedComponents: .date)
                    }
                    Toggle("Automatically Add Spending", isOn: $draft.automaticAssignment)
                }
            } footer: {
                if let problem = draft.datesProblem {
                    Text(problem).foregroundStyle(.red)
                } else if draft.hasDates && draft.automaticAssignment {
                    Text("While this trip is active, new expenses and card purchases dated within its window are added automatically.")
                } else if draft.hasDates {
                    Text("Use the trip’s dates to review transactions you can add together.")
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
