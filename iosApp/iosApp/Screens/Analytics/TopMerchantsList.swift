import SwiftUI

struct TopMerchantsList: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    @ObservedObject private var merchantAliases = MerchantAliasStore.shared
    let merchants: [MerchantRankingItem]
    /// Drill-through to the merchant's transactions (Android parity).
    var onSelect: ((MerchantRankingItem) -> Void)? = nil
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            Text("Top Merchants")
                .font(AppTypography.headline)

            if merchants.isEmpty {
                Text("No merchant data to show")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, minHeight: 60)
            } else {
                ForEach(Array(merchants.enumerated()), id: \.element.id) { index, merchant in
                    merchantRow(merchant, rank: index + 1)
                }
            }
        }
        .padding(AppSpacing.md)
        .background(AppColors.surface(isAmoled: isAmoled))
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.medium))
        .task { await merchantAliases.loadIfNeeded() }
    }

    private func merchantRow(_ merchant: MerchantRankingItem, rank: Int) -> some View {
        Button {
            onSelect?(merchant)
        } label: {
            merchantRowContent(merchant, rank: rank)
        }
        .buttonStyle(.plain)
    }

    private func merchantRowContent(_ merchant: MerchantRankingItem, rank: Int) -> some View {
        HStack(spacing: AppSpacing.sm) {
            Text("\(rank)")
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
                .frame(width: 20)

            VStack(alignment: .leading, spacing: 2) {
                MaskedText(merchantAliases.displayName(for: merchant.name))
                    .font(AppTypography.body)
                    .lineLimit(1)
                Text("\(merchant.count) \(merchant.count == 1 ? "transaction" : "transactions")")
                    .font(AppTypography.caption2)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            MoneyText(minorUnits: merchant.totalMinor, currency: CurrencyManager.shared.displayCurrency)
                .font(AppTypography.amountSmall)

            if onSelect != nil {
                Image(systemName: "chevron.right")
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
            }
        }
        .padding(.vertical, AppSpacing.xs)
        .contentShape(Rectangle())
    }
}
