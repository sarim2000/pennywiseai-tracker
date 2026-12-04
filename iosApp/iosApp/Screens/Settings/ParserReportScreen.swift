import SwiftUI

struct ParserReportScreen: View {
    let sourceMessage: String?
    @State private var bank: String
    @State private var region = ""
    @State private var problem = ""
    @State private var sample = ""
    @State private var includeSample = false
    @State private var approvedSample = false
    @State private var preview: ParserReportPreviewContent?

    init(sourceMessage: String? = nil, suggestedBank: String = "") {
        self.sourceMessage = sourceMessage
        _bank = State(initialValue: suggestedBank)
    }

    var body: some View {
        Form {
            Section("Parser Issue") {
                TextField("Bank", text: $bank)
                TextField("Country or currency (optional)", text: $region)
                TextField("What did PennyWise get wrong?", text: $problem, axis: .vertical)
                    .lineLimit(2...5)
            }

            Section {
                Toggle("Include an example message", isOn: $includeSample)
                if includeSample {
                    if let sourceMessage, sample.isEmpty {
                        Button("Prepare a redacted example") {
                            sample = ParserReportDraft.redact(sourceMessage)
                        }
                    }
                    TextEditor(text: $sample)
                        .frame(minHeight: 100)
                        .accessibilityLabel("Editable example message")
                    Toggle("I reviewed the example for private information", isOn: $approvedSample)
                }
            } header: {
                Text("Optional Example")
            } footer: {
                if includeSample {
                    Text("Use fictional names, amounts and references. Keep the message layout.")
                }
            }

            Button("Review Report") {
                let text = ParserReportDraft.make(
                    bank: bank, region: region, problem: problem,
                    approvedSample: includeSample && approvedSample ? sample : nil
                )
                preview = ParserReportPreviewContent(text: text)
            }
            .disabled(bank.trimmed.isEmpty || problem.trimmed.isEmpty || includeSample && (!approvedSample || sample.trimmed.isEmpty))
        }
        .modifier(ParserReportPrivacyCover())
        .navigationTitle("Bank Parser Report")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: sample) { _ in approvedSample = false }
        .onChange(of: includeSample) { _ in approvedSample = false }
        .sheet(item: $preview) { content in
            ParserReportPreview(content: content)
        }
    }
}

struct ParserReportPreviewContent: Identifiable {
    let id = UUID()
    let text: String

    func visibleReport(hidingAmounts: Bool) -> String {
        AmountPrivacy.maskAmounts(in: text, hidden: hidingAmounts)
    }
}

private struct ParserReportPreview: View {
    let content: ParserReportPreviewContent
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var appLock = AppLockManager.shared
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @State private var share = false
    @State private var sharedText = ""

    var body: some View {
        let report = content.visibleReport(hidingAmounts: amountsHidden)
        NavigationStack {
            ScrollView {
                Text(report)
                    .accessibilityLabel(AmountPrivacy.spoken(report))
                    .font(.body.monospaced())
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(AppSpacing.lg)
            }
            .navigationTitle("Review Report")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Back", role: .cancel) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Share Report") {
                        sharedText = report
                        share = true
                    }
                    .disabled(appLock.isLocked)
                }
            }
            .modifier(ParserReportPrivacyCover())
        }
        .sheet(isPresented: $share) {
            ShareSheet(activityItems: [sharedText])
        }
    }
}

private struct ParserReportPrivacyCover: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared

    func body(content: Content) -> some View {
        let covered = appLock.isLocked || appLock.appLockEnabled && scenePhase != .active
        content
            .accessibilityHidden(covered)
            .allowsHitTesting(!covered)
            .overlay {
                if appLock.isLocked { LockScreenView() }
                else if covered { Rectangle().fill(.ultraThickMaterial).ignoresSafeArea() }
            }
    }
}

enum ParserReportDraft {
    static func make(bank: String, region: String, problem: String, approvedSample: String?) -> String {
        var sections = [
            "PennyWise iOS bank parser report",
            "Bank: \(bank.trimmed.prefix(120))",
        ]
        if !region.trimmed.isEmpty { sections.append("Country or currency: \(region.trimmed.prefix(80))") }
        sections.append("Issue: \(problem.trimmed.prefix(2_000))")
        if let approvedSample, !approvedSample.trimmed.isEmpty {
            sections.append("Reviewed example message:\n\(approvedSample.trimmed.prefix(4_000))")
        }
        return sections.joined(separator: "\n\n")
    }

    static func redact(_ source: String) -> String {
        let text = String(source.prefix(4_000))
        let original = text as NSString
        let mutable = NSMutableString(string: text)
        let range = NSRange(location: 0, length: original.length)
        let matches = privateTokens.matches(in: text, range: range)
        for match in matches.reversed() {
            let part = original.substring(with: match.range)
            if match.range(at: 1).location != NSNotFound {
                mutable.replaceCharacters(in: match.range, with: String(repeating: "1", count: part.unicodeScalars.count))
            } else if !vocabulary.contains(part.uppercased()) {
                mutable.replaceCharacters(in: match.range, with: "EXAMPLE")
            }
        }
        return (mutable as String).replacingOccurrences(of: #"[^\p{L}\p{M}\p{Nd} \t\n\r.,:;=+\-/$@#*%()₹€£¥]"#, with: " ", options: .regularExpression)
    }

    private static let privateTokens = try! NSRegularExpression(
        pattern: #"[\p{L}\p{M}\p{Nd}._%+-]+@[\p{L}\p{Nd}](?:[\p{L}\p{M}\p{Nd}.-]*[\p{L}\p{Nd}])?|[\p{L}\p{M}]+|(\p{Nd}+)"#
    )
    private static let vocabulary = Set([
        "A", "A/C", "ACCOUNT", "ACCT", "AMOUNT", "ATM", "AT", "AVAIL", "AVAILABLE", "BAL", "BALANCE",
        "BANK", "BY", "CARD", "CREDIT", "CREDITED", "CR", "DEBIT", "DEBITED", "DR", "ENDING", "EXPENSE",
        "FOR", "FROM", "INCOME", "INFO", "IS", "NO", "OF", "ON", "PAID", "PAYMENT", "PURCHASE", "RECEIVED",
        "REF", "REFERENCE", "REFUND", "RS", "SENT", "SPENT", "TO", "TOTAL", "TRANSACTION", "TRANSFER",
        "TXN", "UPI", "VIA", "WITHDRAWAL", "YOUR", "YOU"
    ]).union(CurrencyPickerScreen.currencies.map(\.code))
}

private extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}
