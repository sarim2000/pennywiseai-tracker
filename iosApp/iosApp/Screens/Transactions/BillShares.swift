import Shared
import SwiftUI

struct BillShareSection: View {
    enum Context {
        case transaction(SharedRecentTransactionItem)
        case loan(SharedLoanItem)
    }

    let context: Context
    let facade: PennyWiseSharedFacade
    var onChange: (() -> Void)? = nil

    @State private var shares: [SharedBillShareItem] = []
    @State private var showingAdd = false
    @State private var loaded = false

    private var service: BillSharing { facade.billSharing() }

    var body: some View {
        switch context {
        case .transaction(let item):
            Section("Bill Shares") {
                ForEach(shares, id: \.uid) { share in
                    NavigationLink {
                        LoanDetailScreen(loanId: share.loanId, facade: facade)
                    } label: {
                        shareRow(share, title: share.personName)
                    }
                }
                if !shares.isEmpty {
                    LabeledContent("Your Share") {
                        MoneyText(minorUnits: max(0, item.amountMinor - item.billShareMinor), currency: item.currency)
                    }
                }
                if item.billShareMinor < item.amountMinor {
                    Button {
                        showingAdd = true
                    } label: {
                        Label("Add Person’s Share", systemImage: "person.badge.plus")
                    }
                }
            }
            .task(id: item.transactionId) { await load() }
            .sheet(isPresented: $showingAdd) {
                BillShareEditor(source: item, facade: facade) {
                    onChange?()
                    Task { await load() }
                }
            }
        case .loan(let loan):
            Group {
                if !shares.isEmpty {
                    Section("Bill Shares") {
                        ForEach(shares, id: \.uid) { share in
                            let date = Date(epochMillis: share.occurredAtEpochMillis).formatted(date: .abbreviated, time: .omitted)
                            if let transactionId = share.transactionId {
                                NavigationLink {
                                    TransactionDetailView(transactionId: transactionId.int64Value, facade: facade, onUpdate: {
                                        Task { await load() }
                                    })
                                } label: {
                                    shareRow(share, title: date)
                                }
                            } else {
                                shareRow(share, title: date)
                            }
                        }
                    }
                } else if !loaded {
                    ProgressView().accessibilityLabel("Loading bill shares")
                }
            }
            .task(id: loan.id) { await load() }
        }
    }

    private func shareRow(_ share: SharedBillShareItem, title: String) -> some View {
        HStack {
            MaskedText(title)
            Spacer()
            MoneyText(minorUnits: share.amountMinor, currency: share.currency)
                .font(AppTypography.amountSmall)
        }
    }

    private func load() async {
        defer { if !Task.isCancelled { loaded = true } }
        do {
            let read: [SharedBillShareItem]
            switch context {
            case .transaction(let item):
                read = try await service.sharesForTransaction(transactionId: item.transactionId)
            case .loan(let loan):
                read = try await service.sharesForLoan(loanId: loan.id)
            }
            if !Task.isCancelled { shares = read }
        } catch {
            // A deleted source simply has no section to reload.
        }
    }
}

private struct BillShareEditor: View {
    let source: SharedRecentTransactionItem
    let facade: PennyWiseSharedFacade
    let onSave: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var amount = ""
    @State private var selectedLoan: Int64?
    @State private var eligible: [SharedLoanItem] = []
    @State private var availability: BillShareAvailability?
    @State private var saving = false
    @State private var error: String?
    @State private var uid = UUID().uuidString

    private var service: BillSharing { facade.billSharing() }

    private var amountMinor: Int64? {
        AmountFormatter.minorUnits(field: amount, currency: source.currency)
    }

    private var canSave: Bool {
        guard let availability, availability.problem == nil, let amountMinor,
              amountMinor > 0, amountMinor <= availability.availableMinor else { return false }
        return selectedLoan != nil || !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("Person") {
                    if !eligible.isEmpty {
                        Picker("Add To", selection: $selectedLoan) {
                            Text("New Person").tag(Int64?.none)
                            ForEach(eligible) { loan in
                                MaskedText(loan.personName).tag(Optional(loan.id))
                            }
                        }
                    }
                    if selectedLoan == nil {
                        TextField("Name", text: $name)
                            .textInputAutocapitalization(.words)
                    }
                }
                Section {
                    HStack {
                        Text(source.currency).foregroundStyle(.secondary)
                        TextField("Share Amount", text: $amount)
                            .keyboardType(.decimalPad)
                    }
                    if let availability {
                        MoneyText(minorUnits: availability.availableMinor, currency: availability.currency, suffix: " available")
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                    }
                } footer: {
                    if let reason = availability?.problem ?? AmountFormatter.entryProblem(field: amount, currency: source.currency) {
                        Text(reason).foregroundStyle(.red)
                    } else if let amountMinor, let availability, amountMinor > availability.availableMinor {
                        Text("That exceeds the bill’s available share.").foregroundStyle(.red)
                    } else {
                        Text("This records what the person owes in Loans.")
                    }
                }
            }
            .navigationTitle("Add Bill Share")
            .navigationBarTitleDisplayMode(.inline)
            .interactiveDismissDisabled(saving)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.disabled(saving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save).disabled(!canSave || saving)
                }
            }
            .task {
                do {
                    let scopedFacade = facade
                    let options = await Task.detached { scopedFacade.getLoans() }.value
                    eligible = options.filter { $0.isLent && !$0.isArchived && $0.currency == source.currency }
                    availability = try await service.availability(transactionId: source.transactionId)
                } catch {
                    self.error = String(localized: "Couldn’t load the bill.")
                }
            }
            .alert("Couldn’t Save Bill Share", isPresented: Binding(
                get: { error != nil }, set: { if !$0 { error = nil } }
            )) {
                Button("OK", role: .cancel) {}
            } message: {
                if let error { Text(error) }
            }
        }
    }

    private func save() {
        guard !saving, canSave, let amountMinor else { return }
        saving = true
        Task {
            defer { saving = false }
            do {
                if let problem = try await service.allocate(
                    uid: uid, transactionId: source.transactionId, amountMinor: amountMinor,
                    existingLoanId: selectedLoan.map { KotlinLong(value: $0) }, newPersonName: selectedLoan == nil ? name : nil
                ) {
                    error = problem
                    availability = try await service.availability(transactionId: source.transactionId)
                } else {
                    onSave()
                    dismiss()
                }
            } catch {
                self.error = String(localized: "Couldn’t save the bill share.")
            }
        }
    }
}
