import Shared
import SwiftUI

/// The one transaction row: a card on Home / Account detail, plain inside the
/// Transactions list. Callers wrap it in a Button or NavigationLink.
struct TransactionRow: View {
    let item: SharedRecentTransactionItem
    var isCard = true
    /// The row is one part of a split transaction (a list narrowed to a category shows the part).
    var isSplitPart = false
    @Environment(\.isAmoledActive) private var isAmoled
    @ObservedObject private var merchantAliases = MerchantAliasStore.shared

    private var isSplit: Bool { !item.splits.isEmpty }

    /// A split row counts in several categories, so it shows none of them.
    private var iconInfo: CategoryIconInfo {
        isSplit ? CategoryIconInfo(systemName: "arrow.triangle.branch", color: .gray) : AppColors.categoryIcon(for: item.category)
    }

    /// "21 Oct", with the year only when it isn't this year.
    private var dateText: String {
        let date = Date(epochMillis: item.occurredAtEpochMillis)
        let thisYear = Calendar.current.isDate(date, equalTo: Date(), toGranularity: .year)
        return date.formatted(as: thisYear ? "dd MMM" : "dd MMM yyyy")
    }

    /// "Refund" or "Excluded" (Android's row tags), nil for a row counted as its type.
    private var countingTag: String? {
        if item.excludedFromAnalytics { return String(localized: "Excluded") }
        return PeriodSpending.shared.isRefund(row: item) ? String(localized: "Refund") : nil
    }

    /// "Split" in place of the category for a split row; after it for one of its parts.
    private var tags: [String] {
        [isSplitPart ? String(localized: "Split") : nil, countingTag].compactMap { $0 }
    }

    var body: some View {
        HStack(alignment: .center, spacing: AppSpacing.md) {
            ZStack {
                Circle()
                    .fill(iconInfo.color.opacity(0.15))
                    .frame(width: 42, height: 42)
                CategoryGlyph(category: isSplit ? nil : item.category, fallback: iconInfo)
                    .font(.system(size: 18))
            }

            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                MaskedText(merchantAliases.displayName(for: item))
                    .font(AppTypography.body)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                HStack(spacing: AppSpacing.xs) {
                    Text(isSplit ? String(localized: "Split") : item.category)
                        .lineLimit(1)
                        .layoutPriority(1)
                    // How the row counts, so a list shows which rows the figures treat differently.
                    ForEach(tags, id: \.self) { tag in
                        Text("\u{00B7}")
                        Text(tag)
                            .lineLimit(1)
                            .fixedSize()
                    }
                    // Whether someone pays it back: a label, so it gives way to the category when narrow.
                    if let reimbursement = ReimbursementState(item).rowTag {
                        Text("\u{00B7}")
                        Text(reimbursement)
                            .lineLimit(1)
                    }
                    Text("\u{00B7}")
                    Text(dateText)
                        .lineLimit(1)
                        .fixedSize()
                }
                .font(AppTypography.caption2)
                .foregroundStyle(.secondary)
            }

            Spacer()

            AmountText(
                amountMinor: item.amountMinor,
                currency: item.currency,
                transactionType: item.transactionType
            )
            // The amount wins the row's width: the merchant/category truncate
            // instead of the number wrapping mid-figure.
            .lineLimit(1)
            .minimumScaleFactor(0.7)
            .layoutPriority(1)
        }
        .padding(isCard ? AppSpacing.md : 0)
        .padding(.vertical, isCard ? 0 : AppSpacing.xs)
        .background(isCard ? AppColors.surface(isAmoled: isAmoled) : .clear)
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.medium))
        .contentShape(Rectangle())
        .task { await merchantAliases.loadIfNeeded() }
    }
}
