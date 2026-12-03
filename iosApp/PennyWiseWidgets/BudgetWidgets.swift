import SwiftUI
import WidgetKit

protocol FinancialWidgetKind {
    static var kind: WidgetSnapshot.Kind { get }
}

enum BudgetWidgetKind: FinancialWidgetKind { static let kind: WidgetSnapshot.Kind = .budgets }
enum RecentWidgetKind: FinancialWidgetKind { static let kind: WidgetSnapshot.Kind = .recent }
enum SpendingWidgetKind: FinancialWidgetKind { static let kind: WidgetSnapshot.Kind = .spending }
enum GoalWidgetKind: FinancialWidgetKind { static let kind: WidgetSnapshot.Kind = .goals }
enum BillsWidgetKind: FinancialWidgetKind { static let kind: WidgetSnapshot.Kind = .bills }
enum ChallengeWidgetKind: FinancialWidgetKind { static let kind: WidgetSnapshot.Kind = .challenge }

struct FinancialWidget<Definition: FinancialWidgetKind>: Widget {
    private let kind = Definition.kind

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind.identifier, provider: FinancialTimeline(kind: kind)) { entry in
            FinancialWidgetView(kind: kind, entry: entry)
        }
        .configurationDisplayName(kind.title)
        .description(kind.explanation)
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

private struct FinancialTimeline: TimelineProvider {
    struct Entry: TimelineEntry {
        let date: Date
        let summary: WidgetSnapshot.Summary?
        var isPlaceholder = false
    }

    let kind: WidgetSnapshot.Kind

    func placeholder(in context: Context) -> Entry {
        Entry(date: .now, summary: nil, isPlaceholder: true)
    }

    func getSnapshot(in context: Context, completion: @escaping (Entry) -> Void) {
        // Widget gallery previews do not show the active ledger.
        if context.isPreview {
            completion(placeholder(in: context))
        } else {
            completion(currentEntry())
        }
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<Entry>) -> Void) {
        let entry = currentEntry()
        var entries = [entry]
        if let expires = entry.summary?.expires {
            entries.append(Entry(date: expires, summary: nil))
        }
        completion(Timeline(entries: entries, policy: .never))
    }

    private func currentEntry() -> Entry {
        let now = Date.now
        return Entry(date: now, summary: WidgetSnapshotStore().load()?.summary(for: kind, at: now))
    }
}

private struct FinancialWidgetView: View {
    @Environment(\.widgetFamily) private var family
    let kind: WidgetSnapshot.Kind
    let entry: FinancialTimeline.Entry

    var body: some View {
        Group {
            if #available(iOS 17.0, *) {
                content.containerBackground(.fill.tertiary, for: .widget)
            } else {
                content.padding()
            }
        }
        .widgetURL(URL(string: "pennywise://home"))
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label(kind.title, systemImage: kind.symbol)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.accentColor)
                .widgetAccentable()
                .lineLimit(1)

            if let summary = entry.summary, !summary.rows.isEmpty {
                if family == .systemSmall {
                    let row = summary.rows[0]
                    VStack(alignment: .leading, spacing: 4) {
                        Text(row.amount).font(.title3.bold().monospacedDigit()).minimumScaleFactor(0.70)
                        Text(row.title).font(.caption).foregroundStyle(.secondary)
                        if let subtitle = row.subtitle {
                            Text(subtitle).font(.caption2).foregroundStyle(.secondary)
                        } else if let date = row.date {
                            Text(date, format: .dateTime.month(.abbreviated).day()).font(.caption2).foregroundStyle(.secondary)
                        }
                    }
                    .lineLimit(1)
                    .privacySensitive()
                } else {
                    VStack(alignment: .leading, spacing: 4) {
                        ForEach(Array(summary.rows.enumerated()), id: \.offset) { _, row in
                            HStack(spacing: 8) {
                                Text(row.title)
                                Spacer(minLength: 4)
                                if let subtitle = row.subtitle {
                                    Text(subtitle).foregroundStyle(.secondary).font(.caption2)
                                } else if let date = row.date {
                                    Text(date, format: .dateTime.month(.abbreviated).day()).foregroundStyle(.secondary)
                                }
                                Text(row.amount).fontWeight(.semibold).monospacedDigit()
                            }
                            .font(.caption)
                            .lineLimit(1)
                            .accessibilityElement(children: .combine)
                        }
                    }
                    .privacySensitive()
                }
            } else {
                VStack(alignment: .leading, spacing: 3) {
                    if entry.summary != nil {
                        Text(kind.emptyTitle)
                    } else if entry.isPlaceholder {
                        Text("Widget details")
                    } else {
                        Text("Open PennyWise")
                        Text("Widget details may be hidden or need refreshing.")
                            .font(.caption2)
                    }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
}

private extension WidgetSnapshot.Kind {
    var title: LocalizedStringKey {
        switch self {
        case .budgets: "Budgets"
        case .recent: "Recent Activity"
        case .spending: "This Month’s Spending"
        case .goals: "Savings Goals"
        case .bills: "Upcoming Bills"
        case .challenge: "Spending Challenge"
        }
    }

    var explanation: LocalizedStringKey {
        switch self {
        case .budgets: "See how much you’ve spent from your budgets."
        case .recent: "See your most recent transactions."
        case .spending: "See this month’s spending by currency."
        case .goals: "See your progress toward active savings goals."
        case .bills: "See bills due in the next 30 days."
        case .challenge: "See clean days in your current spending challenge."
        }
    }

    var emptyTitle: LocalizedStringKey {
        switch self {
        case .budgets: "No active budgets"
        case .recent: "No transactions yet"
        case .spending: "No spending this month"
        case .goals: "No active savings goals"
        case .bills: "No upcoming bills"
        case .challenge: "No active challenge"
        }
    }

    var symbol: String {
        switch self {
        case .budgets: "chart.pie"
        case .recent: "list.bullet.rectangle"
        case .spending: "chart.bar"
        case .goals: "target"
        case .bills: "calendar"
        case .challenge: "flag.checkered"
        }
    }
}
