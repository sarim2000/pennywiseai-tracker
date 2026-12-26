import Shared
import SwiftUI

/// A transaction's tags as they're being picked: every tag to choose from, and the ones ticked.
/// Names are compared the way the shared store compares them (`Tags`), so typing "trip" ticks the
/// existing "Trip" instead of adding a second one.
struct TagDraft: Equatable {
    /// Longer than this is refused as typed, so a tag fits on one row.
    static let maxLength = 40

    private(set) var options: [String]
    private(set) var selected: [String]

    /// [existing] are the tags in use; [current] are the row's own, which come first if missing.
    init(existing: [String], current: [String]) {
        let current = Tags.shared.distinct(names: current)
        options = Tags.shared.distinct(names: existing + current)
        selected = current
    }

    func isSelected(_ name: String) -> Bool {
        selected.contains { Self.sameTag($0, name) }
    }

    mutating func toggle(_ name: String) {
        if isSelected(name) {
            selected.removeAll { Self.sameTag($0, name) }
        } else {
            selected.append(name)
        }
    }

    /// Whether [typed] can be added: something is left of it once trimmed, and it isn't too long.
    static func canAdd(_ typed: String) -> Bool {
        guard let name = Tags.shared.normalize(name: typed) else { return false }
        return name.count <= maxLength
    }

    /// Ticks the tag [typed] names, adding it to the options when it's new. False when it can't be added.
    @discardableResult
    mutating func add(_ typed: String) -> Bool {
        guard Self.canAdd(typed), let name = Tags.shared.normalize(name: typed) else { return false }
        let existing = options.first { Self.sameTag($0, name) }
        if existing == nil { options.append(name) }
        if !isSelected(name) { selected.append(existing ?? name) }
        return true
    }

    private static func sameTag(_ a: String, _ b: String) -> Bool {
        Tags.shared.key(name: a) == Tags.shared.key(name: b)
    }
}

/// Picks a transaction's tags: tick the ones in use or type a new one. Save replaces the row's set
/// in one write. A tag no transaction carries any more disappears on its own.
struct TagPickerSheet: View {
    let transactionId: Int64
    let facade: PennyWiseSharedFacade
    var onSaved: () -> Void

    @ObservedObject private var themeManager = ThemeManager.shared
    @Environment(\.dismiss) private var dismiss
    @State private var draft = TagDraft(existing: [], current: [])
    @State private var newName = ""
    @State private var errorMessage: String?
    @State private var loaded = false
    /// The row's tags couldn't be read: saving now would replace them with a guess.
    @State private var loadFailed = false
    /// One write per sheet: a second tap while it closes must not try again.
    @State private var saved = false

    var body: some View {
        NavigationStack {
            List {
                if loadFailed {
                    Section {
                        Label("Couldn't read this transaction's tags. Close and try again.", systemImage: "exclamationmark.triangle")
                            .foregroundStyle(.secondary)
                    }
                }

                Section {
                    HStack {
                        TextField("New Tag", text: $newName)
                            .submitLabel(.done)
                            .onSubmit(addTyped)
                        Button("Add", action: addTyped)
                            .disabled(!TagDraft.canAdd(newName))
                    }
                } footer: {
                    if Tags.shared.normalize(name: newName).map({ $0.count > TagDraft.maxLength }) == true {
                        Text("A tag can be up to \(TagDraft.maxLength) characters.")
                    } else if draft.options.isEmpty {
                        Text(Self.explanation)
                    }
                }

                if !draft.options.isEmpty {
                    Section {
                        ForEach(draft.options, id: \.self) { name in
                            Button {
                                draft.toggle(name)
                            } label: {
                                HStack {
                                    // The name reads as text, not a link; the symbol keeps the tint.
                                    Label {
                                        Text(name).foregroundStyle(Color.primary)
                                    } icon: {
                                        Image(systemName: "number")
                                    }
                                    Spacer()
                                    if draft.isSelected(name) {
                                        Image(systemName: "checkmark")
                                            .foregroundStyle(.tint)
                                            .accessibilityHidden(true)
                                    }
                                }
                            }
                            .accessibilityAddTraits(draft.isSelected(name) ? .isSelected : [])
                        }
                    } header: {
                        Text("Tags")
                    } footer: {
                        Text(Self.explanation)
                    }
                }
            }
            .navigationTitle("Tags")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save)
                        // A name too long to add would be dropped without a word: fix it first.
                        .disabled(!loaded || saved || typedButRefused)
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
        .onAppear(perform: load)
    }

    private static let explanation: LocalizedStringKey =
        "Tags group transactions across categories, like a trip or a project. Filter by one in Transactions."

    /// Something is typed in the field that Save couldn't add.
    private var typedButRefused: Bool {
        Tags.shared.normalize(name: newName) != nil && !TagDraft.canAdd(newName)
    }

    private func load() {
        guard !loaded else { return }
        guard let current = facade.getTransactionTags(transactionId: transactionId) else {
            loadFailed = true
            return
        }
        draft = TagDraft(existing: facade.getTags().map(\.name), current: current)
        loadFailed = false
        loaded = true
    }

    private func addTyped() {
        if draft.add(newName) { newName = "" }
    }

    private func save() {
        guard !saved else { return }
        // A name typed but not yet added is meant too.
        if TagDraft.canAdd(newName) { addTyped() }
        if let problem = facade.setTransactionTags(transactionId: transactionId, names: draft.selected) {
            errorMessage = problem
            return
        }
        saved = true
        onSaved()
        dismiss()
    }
}
