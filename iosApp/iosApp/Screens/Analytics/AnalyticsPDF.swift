import Foundation
import Shared
import UIKit

struct AnalyticsPDF: Identifiable {
    let url: URL
    var id: URL { url }

    static func create(
        period: SpendingPeriod,
        periodName: String?,
        summary: AnalyticsSummaryData,
        grouping: AnalyticsGrouping,
        filter: AnalyticsTypeFilter,
        groups: [AnalyticsGroup],
        hidden: Bool
    ) throws -> AnalyticsPDF {
        let title = String(localized: "PennyWise spending report")
        let heading = UIFont.preferredFont(forTextStyle: .headline)
        let body = UIFont.preferredFont(forTextStyle: .body)
        let bounds = CGRect(x: 0, y: 0, width: 612, height: 792)
        let margin: CGFloat = 42
        let bodyWidth = bounds.width - margin * 2
        let format = UIGraphicsPDFRendererFormat()
        format.documentInfo = [kCGPDFContextTitle as String: title]
        let renderer = UIGraphicsPDFRenderer(bounds: bounds, format: format)
        let data = renderer.pdfData { context in
            var y = margin
            context.beginPage()

            func write(_ text: String, font: UIFont? = nil) {
                let attributes: [NSAttributedString.Key: Any] = [.font: font ?? body, .foregroundColor: UIColor.black]
                let value = NSString(string: text)
                let height = ceil(value.boundingRect(
                    with: CGSize(width: bodyWidth, height: .greatestFiniteMagnitude),
                    options: [.usesLineFragmentOrigin, .usesFontLeading],
                    attributes: attributes,
                    context: nil
                ).height)
                if y + height > bounds.height - margin {
                    context.beginPage()
                    y = margin
                }
                value.draw(
                    with: CGRect(x: margin, y: y, width: bodyWidth, height: min(height, bounds.height - margin * 2)),
                    options: [.usesLineFragmentOrigin, .usesFontLeading, .truncatesLastVisibleLine],
                    attributes: attributes,
                    context: nil
                )
                y += height + 8
            }

            write(title, font: .boldSystemFont(ofSize: 22))
            if periodName == AnalyticsPeriod.allTime.rawValue {
                write(String(localized: "All Time"))
            } else {
                let start = period.start.formatted(date: .abbreviated, time: .omitted)
                let end = period.end.addingTimeInterval(-1).formatted(date: .abbreviated, time: .omitted)
                write("\(start) – \(end)")
            }
            y += 8
            write(String(localized: "Income") + "  " + formatted(summary.income, hidden: hidden))
            write(String(localized: "Expenses") + "  " + formatted(summary.totalSpending, hidden: hidden))
            write(String(localized: "Net") + "  " + formatted(summary.net, hidden: hidden))
            y += 12
            let filterName = NSLocalizedString(filter.rawValue, comment: "Analytics transaction filter")
            let groupName = NSLocalizedString(grouping.rawValue, comment: "Analytics breakdown grouping")
            write(String(localized: "\(filterName) by \(groupName)"), font: heading)
            if grouping == .tag {
                write(String(localized: "A transaction with several tags appears under each tag."))
            }
            for group in groups {
                let name = AmountPrivacy.maskAmounts(in: group.title, hidden: hidden)
                let displayed = group.totals.map { formatted($0, hidden: hidden) }
                let unavailable = group.unavailableCurrencies.map { String(localized: "\($0) total unavailable") }
                let amounts = (displayed + unavailable).joined(separator: "  ·  ")
                write("\(name)   \(amounts)")
            }
        }

        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let url = folder.appendingPathComponent("PennyWise Report.pdf")
        do {
            try data.write(to: url, options: [.atomic, .completeFileProtection])
        } catch {
            try? FileManager.default.removeItem(at: folder)
            throw error
        }
        return AnalyticsPDF(url: url)
    }

    private static func formatted(_ total: ConvertedTotal, hidden: Bool) -> String {
        var amounts = total.unconverted.map { formatted($0, hidden: hidden) }
        if total.isTotalUnavailable {
            amounts.insert(String(localized: "Total unavailable"), at: 0)
        } else if total.amountMinor != 0 || amounts.isEmpty {
            amounts.insert(formatted(CurrencyTotal(currency: total.currency, amountMinor: total.amountMinor), hidden: hidden), at: 0)
        }
        return amounts.joined(separator: "  ·  ")
    }

    private static func formatted(_ total: CurrencyTotal, hidden: Bool) -> String {
        let amount = AmountPrivacy.display(minorUnits: total.amountMinor, currency: total.currency, hidden: hidden)
        return "\(total.currency) \(amount)"
    }
}
