import SwiftUI

struct FAQScreen: View {
    var body: some View {
        List {
            FAQCategoryView(
                icon: "arrow.left.arrow.right",
                iconColor: .blue,
                title: "Transaction Types",
                items: [
                    FAQItem(
                        question: "Why are wallet transactions marked as Credit?",
                        answer: "Wallet transactions (Google Pay, PhonePe, etc.) are marked as Credit because they're charged to your bank account or credit card first, not direct bank debits. The actual bank debit is a separate transaction."
                    ),
                    FAQItem(
                        question: "What's the difference between the 5 transaction types?",
                        answer: "Expense: Money going out (purchases, bills)\nIncome: Money coming in (salary, refunds)\nInvestment: Mutual funds, stocks, SIPs\nCredit: Credit card charges, wallet payments\nTransfer: Moving money between your own accounts"
                    ),
                    FAQItem(
                        question: "When should I use Transfer vs Expense?",
                        answer: "Use Transfer when moving money between your own accounts (e.g., savings to checking). Transfers don't affect your net worth. Use Expense for actual spending where money leaves your possession."
                    ),
                ]
            )

            FAQCategoryView(
                icon: "lock.shield",
                iconColor: .green,
                title: "Privacy & Data",
                items: [
                    FAQItem(
                        question: "Is my financial data secure?",
                        answer: "Yes, all your data stays on your device. We don't have any servers or cloud storage. Your financial information never leaves your phone."
                    ),
                    FAQItem(
                        question: "Can I backup my data?",
                        answer: "Yes! You can export and import your data using the backup features available in Settings."
                    ),
                    FAQItem(
                        question: "What data does the app access?",
                        answer: "PennyWise only accesses data you manually enter. The app does not access any other app data on your device."
                    ),
                ]
            )

            FAQCategoryView(
                icon: "building.columns",
                iconColor: .purple,
                title: "Account Management",
                items: [
                    FAQItem(
                        question: "What are manual accounts?",
                        answer: "Manual accounts track cash or any account your bank doesn't text you about. Set its balance when you add it; income and expenses you add to it then move that balance (a credit card keeps the balance you enter). An account added in an earlier version also keeps the balance you enter. Edit the account to correct it at any time."
                    ),
                    FAQItem(
                        question: "How do I track multiple accounts?",
                        answer: "You can add separate accounts with different names in Account Management. Each account tracks its own transactions and balance independently."
                    ),
                ]
            )

            FAQCategoryView(
                icon: "hand.tap",
                iconColor: .orange,
                title: "Quick Add",
                items: [
                    FAQItem(
                        question: "Can I add an expense by tapping the back of my phone?",
                        answer: "Yes. iOS Back Tap can run any shortcut, and PennyWise opens straight to Add Transaction from a link.\n\n1. Open the Shortcuts app and create a new shortcut\n2. Add the \"Open URLs\" action and enter pennywise://add\n3. Name it something like \"Add expense\"\n4. Go to Settings › Accessibility › Touch › Back Tap\n5. Choose Double Tap or Triple Tap, then pick your shortcut\n\nNow a double tap on the back of your phone opens the Add Transaction screen."
                    ),
                    FAQItem(
                        question: "Can I trigger quick add from somewhere other than Back Tap?",
                        answer: "Anything that runs a shortcut can open pennywise://add — put the shortcut on your Home Screen as an icon, in Control Center, or ask Siri for it by name. It works the same way from all of them."
                    ),
                ]
            )

            Section {
                VStack(spacing: AppSpacing.md) {
                    Text("Still Need Help?")
                        .font(AppTypography.headline)

                    Text("If you couldn't find what you're looking for, feel free to report an issue on GitHub.")
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)

                    Button {
                        if let url = URL(string: AppLinks.newIssue) {
                            UIApplication.shared.open(url)
                        }
                    } label: {
                        Label("Report an Issue", systemImage: "exclamationmark.bubble")
                            .font(AppTypography.body)
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                }
                .padding(.vertical, AppSpacing.sm)
                .frame(maxWidth: .infinity)
            }
        }
        .navigationTitle("FAQ")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - FAQ Data

struct FAQItem: Identifiable {
    let id = UUID()
    let question: LocalizedStringKey
    let answer: LocalizedStringKey
}

// MARK: - FAQ Category View

struct FAQCategoryView: View {
    let icon: String
    let iconColor: Color
    let title: LocalizedStringKey
    let items: [FAQItem]

    /// One List row per question: native separators and 44pt rows.
    var body: some View {
        Section {
            ForEach(items) { item in
                FAQItemView(item: item)
            }
        } header: {
            Label {
                Text(title)
            } icon: {
                Image(systemName: icon)
                    .foregroundStyle(iconColor)
            }
        }
    }
}

// MARK: - FAQ Item View

struct FAQItemView: View {
    let item: FAQItem
    @State private var isExpanded = false

    var body: some View {
        DisclosureGroup(isExpanded: $isExpanded) {
            Text(item.answer)
                .font(AppTypography.body)
                .foregroundStyle(.secondary)
                .padding(.vertical, AppSpacing.xs)
        } label: {
            Text(item.question)
                .font(AppTypography.body)
                .foregroundStyle(.primary)
                .padding(.vertical, AppSpacing.xs)
                .frame(minHeight: 44, alignment: .leading)
        }
    }
}
