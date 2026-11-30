import Shared
import SwiftUI

/// What you have minus what you owe, one section per currency: they're never added together.
struct NetWorthScreen: View {
    private let facade = PennyWiseSharedFacade.companion.shared
    @State private var sections: [NetWorthSection] = []
    @State private var loaded = false
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        List {
            if loaded && sections.isEmpty {
                EmptyStateView(
                    title: "Nothing to Count Yet",
                    systemImage: "scalemass",
                    message: "Add an account or a loan to see what you have minus what you owe."
                )
                .listRowBackground(Color.clear)
            }

            ForEach(sections, id: \.currency) { section in
                Section {
                    if section.hasTotal {
                        NetWorthRow(
                            title: "Net Worth",
                            subtitle: nil,
                            systemImage: "equal.circle.fill",
                            tint: .accentColor,
                            amountMinor: section.totalMinor,
                            currency: section.currency,
                            isTotal: true
                        )
                    }
                    ForEach(section.accounts, id: \.accountKey) { account in
                        NetWorthRow(
                            title: account.bankName,
                            subtitle: "••\(account.accountLast4)",
                            systemImage: "building.columns.fill",
                            tint: .blue,
                            amountMinor: account.balanceMinor,
                            currency: section.currency
                        )
                    }
                    ForEach(section.loans) { loan in
                        NetWorthRow(
                            title: loan.personName,
                            subtitle: loan.isLent ? "Owes you" : "You owe",
                            systemImage: loan.isLent ? "arrow.down.left.circle.fill" : "arrow.up.right.circle.fill",
                            tint: loan.isLent ? AppColors.income : AppColors.expense,
                            amountMinor: NetWorth.shared.signedLoanMinor(loan: loan),
                            currency: section.currency
                        )
                    }
                    ForEach(Array(section.cards.enumerated()), id: \.offset) { _, card in
                        NetWorthRow(
                            title: card.bankName,
                            subtitle: "••\(card.last4) · Not counted",
                            systemImage: "creditcard.fill",
                            tint: .orange,
                            amountMinor: card.balanceMinor,
                            currency: section.currency,
                            isMuted: true
                        )
                    }
                } header: {
                    Text(section.currency)
                } footer: {
                    if !section.cards.isEmpty {
                        Text("Card balances aren't counted: a bank message may give what you owe or the limit still available.")
                    }
                }
            }
        }
        .navigationTitle("Net Worth")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear(perform: load)
        .refreshable { load() }
        // A balance may have arrived from a Shortcuts SMS import while in the background.
        .onChange(of: scenePhase) { phase in
            if phase == .active { load() }
        }
    }

    private func load() {
        sections = NetWorth.shared.sections(
            accounts: facade.getAllAccounts(),
            cards: facade.getAllCards(),
            loans: facade.getLoans()
        )
        loaded = true
    }
}

/// A line of a net-worth section; at accessibility sizes the amount goes under the title.
private struct NetWorthRow: View {
    let title: String
    let subtitle: String?
    let systemImage: String
    let tint: Color
    let amountMinor: Int64
    let currency: String
    var isTotal = false
    var isMuted = false
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let large = dynamicTypeSize.isAccessibilitySize
        let layout = large
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: AppSpacing.xs))
            : AnyLayout(HStackLayout(alignment: .center, spacing: AppSpacing.md))
        layout {
            Label {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(isTotal ? AppTypography.headline : AppTypography.body)
                        .lineLimit(large ? 3 : 1)
                    if let subtitle {
                        Text(subtitle)
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                    }
                }
            } icon: {
                Image(systemName: systemImage)
                    .foregroundStyle(tint)
            }
            if !large { Spacer(minLength: AppSpacing.sm) }
            MoneyText(minorUnits: amountMinor, currency: currency)
                .font(isTotal ? AppTypography.amountMedium : AppTypography.amountSmall)
                .foregroundStyle(isMuted ? .secondary : .primary)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
        }
        .padding(.vertical, isTotal ? AppSpacing.xs : 0)
        .accessibilityElement(children: .combine)
    }
}
