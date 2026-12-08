import Shared
import SwiftUI

struct AmountText: View {
    let amountMinor: Int64
    let currency: String
    var transactionType: String? = nil
    var font: Font = AppTypography.amountSmall
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false

    var body: some View {
        Text(formattedAmount)
            .font(font)
            .foregroundStyle(amountColor)
            .accessibilityLabel(AmountPrivacy.spoken(formattedAmount))
    }

    private var formattedAmount: String {
        let base = AmountPrivacy.display(minorUnits: amountMinor, currency: currency, hidden: hidden)
        guard let type = transactionType else { return base }
        let prefix = AppColors.transactionPrefix(for: type)
        return "\(prefix)\(base)"
    }

    private var amountColor: Color {
        guard let type = transactionType else { return .primary }
        return AppColors.transactionColor(for: type)
    }
}

extension ConvertedTotal {
    /// One "+ $12.50" line per currency with no stored rate into `currency`.
    /// These are shown next to the total, never added into it. While amounts are hidden
    /// each line is the bare mask: on a Net figure the sign would give the direction away.
    func unconvertedLines(negated: Bool = false, hidden: Bool = false) -> [String] {
        unconverted.map { total in
            if hidden { return AmountPrivacy.mask }
            if total.amountMinor == .min {
                return negated ? String(localized: "Total unavailable")
                    : AmountPrivacy.display(minorUnits: total.amountMinor, currency: total.currency, hidden: false)
            }
            let value = negated ? -total.amountMinor : total.amountMinor
            let sign = value < 0 ? "\u{2212} " : "+ "
            return sign + AmountPrivacy.display(minorUnits: abs(value), currency: total.currency, hidden: hidden)
        }
    }
}

/// A total converted into the display currency, plus a small line for each
/// currency that couldn't be converted (no stored rate).
struct ConvertedAmountText: View {
    let total: ConvertedTotal
    var font: Font = AppTypography.amountSmall
    var color: Color = .primary
    var alignment: HorizontalAlignment = .leading
    /// Shows the figure with its sign flipped ("Overspent ₹500" for a -₹500 net).
    var negated = false
    var prefix = ""
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false

    var body: some View {
        let showsOriginalTotals = !total.isTotalUnavailable && total.amountMinor == 0 && !total.unconverted.isEmpty
        VStack(alignment: alignment, spacing: 0) {
            if total.isTotalUnavailable || negated && total.amountMinor == .min {
                Text(hidden ? LocalizedStringKey(AmountPrivacy.mask) : "Total unavailable")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            } else if !showsOriginalTotals {
                MoneyText(
                    minorUnits: negated ? -total.amountMinor : total.amountMinor,
                    currency: total.currency,
                    prefix: prefix
                )
                .font(font)
                .foregroundStyle(color)
                .lineLimit(1)
            }
            if showsOriginalTotals {
                ForEach(total.unconverted, id: \.currency) { amount in
                    MoneyText(minorUnits: amount.amountMinor, currency: amount.currency)
                        .font(font)
                        .foregroundStyle(color)
                        .lineLimit(1)
                }
            } else {
                ForEach(Array(total.unconvertedLines(negated: negated, hidden: hidden).enumerated()), id: \.offset) { _, line in
                    Text(line)
                        .font(AppTypography.caption2)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .accessibilityLabel(AmountPrivacy.spoken(line))
                }
            }
        }
    }
}
