import SwiftUI
import WidgetKit

private struct QuickAddEntry: TimelineEntry {
    let date: Date
}

private struct QuickAddProvider: TimelineProvider {
    func placeholder(in context: Context) -> QuickAddEntry {
        QuickAddEntry(date: .now)
    }

    func getSnapshot(in context: Context, completion: @escaping (QuickAddEntry) -> Void) {
        completion(placeholder(in: context))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<QuickAddEntry>) -> Void) {
        completion(Timeline(entries: [placeholder(in: context)], policy: .never))
    }
}

private struct QuickAddWidgetView: View {
    @Environment(\.widgetFamily) private var family

    var body: some View {
        Group {
            if #available(iOS 17.0, *) {
                content.containerBackground(.fill.tertiary, for: .widget)
            } else {
                content.padding()
            }
        }
        .widgetURL(URL(string: "pennywise://add"))
        .accessibilityLabel("Add transaction")
    }

    @ViewBuilder
    private var content: some View {
        switch family {
        case .accessoryCircular:
            ZStack {
                AccessoryWidgetBackground()
                Image(systemName: "plus")
                    .font(.title2.weight(.semibold))
            }
        case .accessoryRectangular:
            Label("Add transaction", systemImage: "plus.circle")
                .font(.headline)
                .widgetAccentable()
        default:
            VStack(alignment: .leading, spacing: 8) {
                Image(systemName: "plus.circle.fill")
                    .font(.largeTitle)
                    .foregroundStyle(Color.accentColor)
                    .widgetAccentable()
                Text("Add transaction")
                    .font(.headline)
                Text("PennyWise")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        }
    }
}

struct QuickAddWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "PennyWiseQuickAdd", provider: QuickAddProvider()) { _ in
            QuickAddWidgetView()
        }
        .configurationDisplayName("Quick Add")
        .description("Open PennyWise to add a transaction.")
        .supportedFamilies([.systemSmall, .accessoryCircular, .accessoryRectangular])
    }
}

@available(iOS 18.0, *)
struct QuickAddControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "PennyWiseQuickAddControl") {
            ControlWidgetButton(action: OpenQuickAddControlIntent()) {
                Label("Add transaction", systemImage: "plus.circle")
            }
        }
        .displayName("Quick Add")
        .description("Open PennyWise to add a transaction.")
    }
}

@main
struct PennyWiseWidgetBundle: WidgetBundle {
    var body: some Widget {
        QuickAddWidget()
        FinancialWidget<BudgetWidgetKind>()
        FinancialWidget<RecentWidgetKind>()
        FinancialWidget<SpendingWidgetKind>()
        FinancialWidget<GoalWidgetKind>()
        FinancialWidget<BillsWidgetKind>()
        FinancialWidget<ChallengeWidgetKind>()
        if #available(iOS 18.0, *) {
            QuickAddControl()
        }
    }
}
