import ImageIO
import Shared
import SwiftUI
import Vision

struct ShareInboxSurface: ViewModifier {
    var facade = PennyWiseSharedFacade.companion.shared
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @AppStorage("hasCompletedOnboarding") private var onboarded = false
    @State private var items: [ShareInbox.Item] = []
    @State private var showing = false

    func body(content: Content) -> some View {
        content
            .safeAreaInset(edge: .top, spacing: 0) {
                if onboarded, scenePhase == .active, !appLock.isLocked, !items.isEmpty {
                    Button {
                        showing = true
                    } label: {
                        HStack {
                            Label("Review shared imports", systemImage: "tray.full")
                            Spacer()
                            Text(items.count.formatted()).fontWeight(.semibold)
                            Image(systemName: "chevron.right").font(.caption.weight(.semibold))
                        }
                        .padding(.horizontal, AppSpacing.md)
                        .padding(.vertical, AppSpacing.sm)
                        .frame(minHeight: 44)
                        .background(.regularMaterial)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Review shared imports")
                    .accessibilityValue(items.count.formatted())
                }
            }
            .sheet(isPresented: $showing) {
                ShareInboxScreen(items: $items, facade: facade)
            }
            .task(id: scenePhase) {
                if scenePhase == .active { await reload() }
            }
            .task(id: appLock.isLocked) {
                if !appLock.isLocked { await reload() }
            }
    }

    @MainActor private func reload() async {
        let latest = await Task.detached(priority: .utility) { ShareInbox().pending() }.value
        guard !Task.isCancelled else { return }
        items = latest
    }
}

private struct ShareInboxScreen: View {
    @Binding var items: [ShareInbox.Item]
    let facade: PennyWiseSharedFacade
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @State private var statement: StatementDocument?
    @State private var confirmingDiscard: ShareInbox.Item?
    @State private var failure: String?

    var body: some View {
        NavigationStack {
            List {
                if items.isEmpty {
                    Text("Shared items will appear here until you import or discard them.")
                        .foregroundStyle(.secondary)
                }
                ForEach(items) { item in
                    row(for: item)
                        .swipeActions {
                            Button("Discard", role: .destructive) { confirmingDiscard = item }
                        }
                }
            }
            .navigationTitle("Shared Imports")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
            }
            .confirmationDialog("Discard Shared Item?", isPresented: Binding(
                get: { confirmingDiscard != nil },
                set: { if !$0 { confirmingDiscard = nil } }
            ), titleVisibility: .visible, presenting: confirmingDiscard) { item in
                Button("Discard", role: .destructive) { resolve(item) }
            }
        }
        .accessibilityHidden(appLock.isLocked || appLock.appLockEnabled && scenePhase != .active)
        .allowsHitTesting(!appLock.isLocked && (!appLock.appLockEnabled || scenePhase == .active))
        .overlay {
            if appLock.isLocked {
                LockScreenView()
            } else if appLock.appLockEnabled, scenePhase != .active {
                Rectangle().fill(.ultraThickMaterial).ignoresSafeArea()
            }
        }
        .sheet(item: $statement) { document in
            StatementImportFlow(document: document, facade: facade, onCommitted: {
                // Only this document's successful commit resolves its queued item, including
                // when its closing-balance review keeps the preview open.
                if let item = items.first(where: { $0.url == document.url }) { resolve(item) }
            }) { _ in }
        }
        .alert("Couldn’t Remove Shared Item", isPresented: Binding(
            get: { failure != nil }, set: { if !$0 { failure = nil } }
        )) {
            Button("OK") { failure = nil }
        } message: {
            Text(failure ?? "")
        }
    }

    @ViewBuilder private func row(for item: ShareInbox.Item) -> some View {
        if item.kind.isStatement {
            Button {
                statement = StatementDocument(url: item.url)
            } label: {
                label(item)
            }
        } else {
            NavigationLink {
                SharedItemReview(item: item, facade: facade) { resolve(item) }
            } label: {
                label(item)
            }
        }
    }

    private func label(_ item: ShareInbox.Item) -> some View {
        VStack(alignment: .leading, spacing: AppSpacing.xs) {
            Text(item.title).font(AppTypography.body)
            Text(item.date, style: .date)
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
        }
        .foregroundStyle(.primary)
    }

    private func resolve(_ item: ShareInbox.Item) {
        do {
            try ShareInbox().remove(item)
            items.removeAll { $0.id == item.id }
        } catch {
            failure = String(localized: "Try discarding the item again.")
        }
    }
}

private struct SharedItemReview: View {
    let item: ShareInbox.Item
    let facade: PennyWiseSharedFacade
    let onResolved: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var recognized: String?
    @State private var draft: SharedImportDraft?
    @State private var resolved = false
    @State private var failed = false

    var body: some View {
        Group {
            if let recognized {
                if item.kind == .text {
                    PasteBankSmsScreen(initialMessage: recognized, facade: facade, onResolved: complete)
                } else {
                    List {
                        Section("Recognized Text") { MaskedText(recognized) }
                        Section {
                            NavigationLink("Review as a transaction") {
                                AddEditTransactionView(
                                    facade: facade,
                                    onSave: { resolved = true; onResolved() },
                                    sharedDraft: draft
                                )
                            }
                            NavigationLink("Review as a bank message") {
                                PasteBankSmsScreen(initialMessage: recognized, facade: facade, onResolved: complete)
                            }
                        }
                    }
                    .navigationTitle("Review Shared Image")
                    .onAppear { if resolved { dismiss() } }
                }
            } else if failed {
                Text("Couldn’t read this item.")
                    .foregroundStyle(.secondary)
            } else {
                ProgressView(item.kind == .image ? "Recognizing text…" : "Reading message…")
            }
        }
        .task {
            let currency = CurrencyManager.shared.displayCurrency
            let url = item.url
            let kind = item.kind
            do {
                let result = try await Task.detached(priority: .userInitiated) {
                    if kind == .image {
                        let lines = try SharedImageRecognition.lines(at: url)
                        return (lines.joined(separator: "\n"), SharedImageRecognition.draft(from: lines, currency: currency))
                    }
                    let data = try ShareInbox.read(url, limit: kind.maximumBytes)
                    guard let text = String(data: data, encoding: .utf8), !text.isEmpty else { throw ShareInbox.QueueError.empty }
                    return (text, nil)
                }.value
                try Task.checkCancellation()
                recognized = result.0
                draft = result.1
            } catch is CancellationError {
                return
            } catch {
                failed = true
            }
        }
    }

    private func complete() {
        onResolved()
        dismiss()
    }
}

struct SharedImportDraft: Sendable {
    let merchant: String?
    let amountMinor: Int64?
    let currency: String
}

enum SharedImageRecognition {
    static func lines(at url: URL) throws -> [String] {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int,
              let height = properties[kCGImagePropertyPixelHeight] as? Int,
              width > 0, height > 0, width <= 50_000_000 / height,
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: 2_400
              ] as CFDictionary) else { throw ShareInbox.QueueError.unsupported }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.automaticallyDetectsLanguage = true
        try VNImageRequestHandler(cgImage: image).perform([request])
        let lines = request.results?.prefix(80).compactMap { result in
            result.topCandidates(1).first.map { String($0.string.prefix(140)) }
        } ?? []
        guard !lines.isEmpty else { throw ShareInbox.QueueError.empty }
        return lines
    }

    static func draft(from lines: [String], currency: String) -> SharedImportDraft? {
        let merchant = lines.first { line in
            line.count >= 3 && line.count <= 64 && line.unicodeScalars.filter(CharacterSet.letters.contains).count >= 3
        }
        var code = currency
        var total: Int64?
        for line in lines.reversed() {
            guard let match = totalPattern.firstMatch(in: line, range: NSRange(line.startIndex..., in: line)),
                  let amountRange = Range(match.range(at: 2), in: line) else { continue }
            let prefix = Range(match.range(at: 1), in: line).map { String(line[$0]) }
            let suffix = Range(match.range(at: 3), in: line).map { String(line[$0]) }
            if let tag = suffix ?? prefix {
                let candidates = CurrencyPickerScreen.currencies.filter {
                    $0.code.caseInsensitiveCompare(tag) == .orderedSame || $0.symbol == tag
                }
                if candidates.count == 1, let known = candidates.first {
                    code = known.code
                } else if !candidates.contains(where: { $0.code == currency }) {
                    continue
                }
            }
            let text = String(line[amountRange]).trimmingCharacters(in: .whitespaces)
            // Ambiguous grouping/decimal marks can be filled in by the user.
            if let amount = AmountFormatter.minorUnits(field: text, currency: code), amount > 0 {
                total = amount
                break
            }
        }
        guard merchant != nil || total != nil else { return nil }
        return SharedImportDraft(merchant: merchant, amountMinor: total, currency: code)
    }

    private static let totalPattern = try! NSRegularExpression(
        pattern: #"^\s*(?:grand\s+total|amount\s+due|total(?:\s+(?:due|paid))?)\s*[:=]?\s*([A-Z]{3}|[€£₹$])?\s*([0-9][0-9., ]*)\s*([A-Z]{3})?\s*$"#,
        options: .caseInsensitive
    )
}
