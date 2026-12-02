package com.pennywiseai.shared.data.bootstrap

/**
 * The built-in categories, in the order the pickers and Settings → Categories
 * list them: everyday spending first, the rarer kinds after, Others last, then
 * income. On Android, installs seeded before a built-in was added get it on their
 * next start (CategoryRepository.addMissingBuiltins), so a new entry needs no
 * migration there; the shared/iOS initializer only seeds an empty table.
 */
object DefaultCategoryData {
    data class CategorySeed(val name: String, val colorHex: String, val isIncome: Boolean)

    val ALL: List<CategorySeed> = listOf(
        CategorySeed("Groceries",          "#5AC85A", false),
        CategorySeed("Food & Dining",      "#FC8019", false),
        CategorySeed("Transportation",     "#37474F", false),
        CategorySeed("Bills & Utilities",  "#4CAF50", false),
        CategorySeed("Rent",               "#7E57C2", false),
        CategorySeed("Shopping",           "#FF9900", false),
        CategorySeed("Healthcare",         "#10847E", false),
        CategorySeed("Subscriptions",      "#5C6BC0", false),
        CategorySeed("Entertainment",      "#E50914", false),
        CategorySeed("Gifts",              "#F9A825", false),
        CategorySeed("Charity",            "#E57373", false),
        CategorySeed("Travel",             "#00BCD4", false),
        CategorySeed("Education",          "#673AB7", false),
        CategorySeed("Personal Care",      "#6A4C93", false),
        CategorySeed("Fitness",            "#FF3278", false),
        CategorySeed("Mobile",             "#2A3890", false),
        CategorySeed("Insurance",          "#0066CC", false),
        CategorySeed("Banking",            "#004C8F", false),
        CategorySeed("Investments",        "#00D09C", false),
        CategorySeed("Others",             "#757575", false),
        CategorySeed("Salary",             "#4CAF50", true),
        CategorySeed("Freelance",          "#1E88E5", true),
        CategorySeed("Income",             "#4CAF50", true)
    )
}
