// S1 spike code: synthetic data and a tiny money formatter. Real data comes
// from core/data, and formatting from the shared CurrencyFormatter, in M2–M3.
package com.pennywiseai.ios.spike

import platform.Foundation.NSUserDefaults
import kotlin.math.abs

internal enum class TxType { Income, Expense, Transfer }

/** A synthetic transaction. Amounts are minor units of [currency]; nothing here is real. */
internal data class MockTransaction(
    val id: Long,
    val merchant: String,
    val category: String,
    val amountMinor: Long,
    val currency: String,
    val type: TxType,
    val day: String,
    val time: String,
)

internal object MockData {
    val transactions: List<MockTransaction> = listOf(
        MockTransaction(1, "Sample Coffee Co", "Food & Dining", 18_000, "INR", TxType.Expense, "Today", "9:12 AM"),
        MockTransaction(2, "Example Metro", "Transport", 6_000, "INR", TxType.Expense, "Today", "8:40 AM"),
        MockTransaction(3, "Demo Grocers", "Groceries", 142_550, "INR", TxType.Expense, "Today", "7:05 AM"),
        MockTransaction(4, "Placeholder Salary", "Salary", 8_500_000, "INR", TxType.Income, "Yesterday", "10:00 AM"),
        MockTransaction(5, "Test Streaming", "Entertainment", 1_299, "USD", TxType.Expense, "Yesterday", "6:30 PM"),
        MockTransaction(6, "Own account", "Transfer", 2_000_000, "INR", TxType.Transfer, "Yesterday", "1:15 PM"),
        MockTransaction(7, "Fictional Fuel", "Fuel", 250_000, "INR", TxType.Expense, "Mon", "5:45 PM"),
        MockTransaction(8, "Mock Pharmacy", "Health", 45_000, "INR", TxType.Expense, "Mon", "11:20 AM"),
        MockTransaction(9, "Sample Bookstore", "Shopping", 2_450, "USD", TxType.Expense, "Sun", "4:10 PM"),
        MockTransaction(10, "Demo Cafe Dubai", "Food & Dining", 3_850, "AED", TxType.Expense, "Sun", "1:30 PM"),
        MockTransaction(11, "Example Gym", "Health", 150_000, "INR", TxType.Expense, "Sat", "7:00 AM"),
        MockTransaction(12, "Refund Example", "Shopping", 89_900, "INR", TxType.Income, "Sat", "3:22 PM"),
    )

    /**
     * A longer list for the Transactions tab: the same rows repeated with fresh ids. The
     * `-pwMockRows <n>` launch argument sets its length, for the scroll baseline in
     * docs/perf-baselines.md; nothing in the UI sets it.
     */
    val longList: List<MockTransaction> = run {
        val rows = NSUserDefaults.standardUserDefaults.integerForKey("pwMockRows").toInt()
        if (rows > 0) {
            List(rows) { i -> transactions[i % transactions.size].copy(id = i + 1L) }
        } else {
            (0 until 5).flatMap { round -> transactions.map { it.copy(id = it.id + round * 100L) } }
        }
    }

    fun byId(id: Long): MockTransaction? = longList.firstOrNull { it.id == id }
}

/**
 * "₹1,425.50", "$12.99", "AED 38.50": the symbol or code, grouped digits, two
 * decimals. A tiny stand-in for CurrencyFormatter; every amount carries its currency.
 */
internal fun formatMoney(amountMinor: Long, currency: String): String {
    val major = abs(amountMinor) / 100
    val cents = (abs(amountMinor) % 100).toString().padStart(2, '0')
    val grouped = major.toString().reversed().chunked(3).joinToString(",").reversed()
    val sign = if (amountMinor < 0) "-" else ""
    return when (currency) {
        "INR" -> "$sign₹$grouped.$cents"
        "USD" -> "$sign$$grouped.$cents"
        else -> "$sign$currency $grouped.$cents"
    }
}

/**
 * Keeps a figure left-to-right inside right-to-left text, so "-₹180.00" doesn't
 * become "₹180.00-". :app's CurrencyFormatter does the same for RTL locales.
 */
internal fun isolateLtr(text: String): String = "\u2066$text\u2069"

/** This month's spending per currency: never summed across currencies. */
internal fun spendingByCurrency(rows: List<MockTransaction>): Map<String, Long> =
    rows.filter { it.type == TxType.Expense }
        .groupBy { it.currency }
        .mapValues { (_, list) -> list.sumOf { it.amountMinor } }
