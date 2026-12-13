package com.pennywiseai.shared.data.bootstrap

object DefaultCategoryData {
    data class CategorySeed(
        val name: String,
        val colorHex: String,
        val isIncome: Boolean,
        val isInvestment: Boolean = false,
        val defaultTag: String? = null
    )

    val ALL: List<CategorySeed> = listOf(
        CategorySeed("Food & Dining",      "#FC8019", false, defaultTag = "WANTS"),
        CategorySeed("Groceries",          "#5AC85A", false, defaultTag = "NEEDS"),
        CategorySeed("Shopping",           "#FF9900", false, defaultTag = "WANTS"),
        CategorySeed("Bills & Utilities",  "#4CAF50", false, defaultTag = "NEEDS"),
        CategorySeed("Entertainment",      "#E50914", false, defaultTag = "WANTS"),
        CategorySeed("Healthcare",         "#10847E", false, defaultTag = "NEEDS"),
        CategorySeed("Investments",        "#00D09C", false, isInvestment = true),
        CategorySeed("Personal Care",      "#FF6699", false, defaultTag = "WANTS"),
        CategorySeed("Education",          "#00BCD4", false, defaultTag = "NEEDS"),
        CategorySeed("Mobile",             "#2A3890", false, defaultTag = "NEEDS"),
        CategorySeed("Insurance",          "#0066CC", false, defaultTag = "NEEDS"),
        CategorySeed("Obligations",        "#795548", false, defaultTag = "NEEDS"),
        CategorySeed("Travel",             "#A67600", false, defaultTag = "WANTS"),
        CategorySeed("Salary",             "#4CAF50", true),
        CategorySeed("Income",             "#4CAF50", true),
        CategorySeed("Interest",           "#00897B", true),
        CategorySeed("Refund",             "#00ACC1", true),
        CategorySeed("Reimbursement",      "#3949AB", true),
        CategorySeed("Rewards",            "#FFB300", true),
        CategorySeed("Others",             "#757575", false, defaultTag = "WANTS"),
        // ── Investment Categories ──
        CategorySeed("Mutual Funds",       "#00D09C", false, isInvestment = true),
        CategorySeed("Crypto",             "#F7931A", false, isInvestment = true),
        CategorySeed("Fixed Deposits",     "#1976D2", false, isInvestment = true),
        CategorySeed("Direct Stocks",      "#2E7D32", false, isInvestment = true),
        CategorySeed("Sovereign Gold Bonds","#FFB300", false, isInvestment = true),
        CategorySeed("Corporate Bonds",    "#5C6BC0", false, isInvestment = true),
        CategorySeed("Real Estate",        "#8D6E63", false, isInvestment = true),
        CategorySeed("F&O",                "#E91E63", false, isInvestment = true),
        CategorySeed("PPF/NSC/NPS",        "#00897B", false, isInvestment = true)
    )
}
