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
    @State private var showingRequest = false
    @ObservedObject private var appLock = AppLockManager.shared
    @Environment(\.scenePhase) private var scenePhase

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
                        if BillSharePaymentRequest.eligible(loan, shares: shares) {
                            Button("Request UPI Payment", systemImage: "square.and.arrow.up") { showingRequest = true }
                        }
                    }
                } else if !loaded {
                    ProgressView().accessibilityLabel("Loading bill shares")
                }
            }
            .task(id: loan.id) { await load() }
            .sheet(isPresented: $showingRequest) {
                if requestVisible {
                    BillSharePaymentRequestSheet(loanID: loan.id, facade: facade)
                        .privacySensitive()
                }
            }
            .onChange(of: requestVisible) { if !$0 { showingRequest = false } }
        }
    }

    private var requestVisible: Bool {
        scenePhase == .active && !appLock.isLocked && facade.isCurrentProfileScope &&
            LocalProfilesStore.shared.activeProfile.id == facade.profileId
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

enum BillSharePaymentRequest {
    static func eligible(_ loan: SharedLoanItem, shares: [SharedBillShareItem]) -> Bool {
        guard loan.isLent, !loan.isSettled, !loan.isArchived, loan.currency == "INR", loan.remainingMinor > 0,
              !shares.isEmpty, shares.allSatisfy({ $0.loanId == loan.id && $0.currency == loan.currency && $0.amountMinor > 0 }) else {
            return false
        }
        // Linked repayments reduce the whole loan, so a mixed loan cannot identify the bill-only debt.
        return shares.reduce(Decimal.zero) { $0 + Decimal($1.amountMinor) } == Decimal(loan.amountMinor)
    }

    static func link(payee: String, name: String, amountMinor: Int64, currency: String) -> URL? {
        let address = payee.trimmingCharacters(in: .whitespacesAndNewlines)
        let displayName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let validAddress = address.range(of: #"^[A-Za-z0-9._-]{2,256}@[A-Za-z][A-Za-z0-9]{1,63}$"#, options: .regularExpression) != nil
        guard currency == "INR", amountMinor > 0, validAddress, displayName.utf8.count <= 80,
              displayName.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        let fraction = amountMinor % 100
        let amount = "\(amountMinor / 100).\(fraction < 10 ? "0" : "")\(fraction)"
        let allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
        let fields = [("pa", address), ("pn", displayName), ("am", amount), ("cu", currency)]
        var components = URLComponents()
        components.scheme = "upi"
        components.host = "pay"
        components.percentEncodedQueryItems = fields.filter { !$0.1.isEmpty }.map { key, value in
            URLQueryItem(name: key, value: value.addingPercentEncoding(withAllowedCharacters: allowed))
        }
        return components.url
    }
}

private struct BillSharePaymentRequestSheet: View {
    let loanID: Int64
    let facade: PennyWiseSharedFacade
    @Environment(\.dismiss) private var dismiss
    @State private var outstanding: Int64?
    @State private var loaded = false
    @State private var payee = ""
    @State private var name = ""

    var body: some View {
        NavigationStack {
            Form {
                if let outstanding {
                    Section {
                        LabeledContent("Amount outstanding") {
                            MoneyText(minorUnits: outstanding, currency: "INR")
                        }
                        TextField("Your UPI ID", text: $payee)
                            .keyboardType(.emailAddress)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                        TextField("Payee name (optional)", text: $name)
                            .textContentType(.name)
                    } footer: {
                        Text("The link contains your UPI ID, payee name if entered, and the remaining amount. Enter the UPI ID that should receive the payment.")
                    }
                    if let link = BillSharePaymentRequest.link(payee: payee, name: name, amountMinor: outstanding, currency: "INR") {
                        Section {
                            ShareLink(item: String(localized: "Please pay the outstanding bill shares using this UPI link.\n\(link.absoluteString)")) {
                                Label("Share Payment Request", systemImage: "square.and.arrow.up")
                            }
                        } footer: {
                            Text("Record the repayment in PennyWise after you receive it.")
                        }
                    }
                } else if loaded {
                    Text("No outstanding INR bill share is available.")
                } else {
                    ProgressView()
                }
            }
            .navigationTitle("UPI Request")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
            .task {
                let shares = try? await facade.billSharing().sharesForLoan(loanId: loanID)
                let loan = await Task.detached { facade.getLoan(id: loanID) }.value
                guard !Task.isCancelled, facade.isCurrentProfileScope else { return }
                if let shares, let loan, BillSharePaymentRequest.eligible(loan, shares: shares) {
                    outstanding = loan.remainingMinor
                }
                loaded = true
            }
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
                        MoneyText(minorUnits: availability.availableMinor, currency: availability.currency, suffix: String(localized: " available"))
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
